package build.raft.app

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.unit.dp
import build.raft.app.base.BasePager
import build.raft.app.base.Utils
import build.raft.app.compat.pager.LocalActivity
import build.raft.app.compat.pager.Page
import build.raft.app.compat.pager.Pager
import build.raft.app.data.AgentDetailSummary
import build.raft.app.data.DataResult
import build.raft.app.data.EmptyReason
import build.raft.app.data.HomeNetworkResponse
import build.raft.app.data.RaftComputersApi
import build.raft.app.data.RaftComputersApiClient
import build.raft.app.data.RuntimeAccountUsageViewer
import build.raft.app.data.SettingsComputerUpgradeRequestSnapshot
import build.raft.app.data.SharedComputersLoadStatus
import build.raft.app.data.SharedComputersServerSlice
import build.raft.app.data.SharedComputersState
import build.raft.app.data.SharedRuntimeAccountUsageStore
import build.raft.app.data.SharedServerMemberStatus
import build.raft.app.data.parseSyncedComputerRow
import build.raft.app.data.runtimeform.v2.RuntimeFormV2Loaded
import build.raft.app.data.runtimeform.v2.initialRuntimeFormV2Values
import build.raft.app.data.runtimeform.v2.parseRuntimeFormV2
import build.raft.app.data.runtimeform.v2.parseRuntimeFormV2Source
import build.raft.app.members.LocalMembersRuntimeAccountUsageAccess
import build.raft.app.members.MembersAgentProfileStatus
import build.raft.app.members.MembersAgentStatusPartGap
import build.raft.app.members.MembersRuntimeAccountUsageAccess
import build.raft.app.model.AgentReadiness
import build.raft.app.model.AgentReadinessFact
import build.raft.app.model.AgentReadinessResource
import build.raft.app.model.AgentStatus
import build.raft.app.model.MemberId
import build.raft.app.model.MemberKind
import build.raft.app.model.MemberProfile
import build.raft.app.model.RaftTimeContext
import build.raft.app.model.ServerId
import build.raft.app.resources.*
import build.raft.designsystem.components.RaftCard
import build.raft.designsystem.theme.RaftTheme
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject

const val COMPUTER_FEATURE_TOO_OLD_VISUAL_PAGE = "compose_computer_feature_too_old_visual"

/** pageData `scene`: the five agent status badges, or the Antigravity model picker. */
const val COMPUTER_FEATURE_TOO_OLD_VISUAL_SCENE = "scene"
const val COMPUTER_FEATURE_TOO_OLD_VISUAL_BADGES = "badges"
const val COMPUTER_FEATURE_TOO_OLD_VISUAL_PICKER = "picker"

/**
 * The web's `computer_feature_too_old` visual cases (slock
 * packages/web/visual-testing/ComputerFeatureTooOldCases.tsx, `ComputerFeatureTooOldCase`), with
 * the web case's own computers, agents and readiness, in its `px-5 py-4 gap-4` section of cards:
 * - `badges`: five agents' status as the profile shows it, the live [MembersAgentProfileStatus]
 *   (blocked with one-click upgrade, blocked without control, Antigravity advisory, advisory with
 *   the Computer link, Built-in advisory while working).
 * - `picker`: the live [RuntimeFormV2Fields] for an Antigravity model chosen on a 1.25.7 Computer,
 *   twice; the capture opens the second one's list (the web opens it with ArrowDown).
 * The computers are read by the app's own machine-row parser; no network.
 */
@Page(COMPUTER_FEATURE_TOO_OLD_VISUAL_PAGE, supportInLocal = true)
internal class ComputerFeatureTooOldVisualPage : BasePager() {
    override fun willInit() {
        super.willInit()
        val scene = pageData.params.optString(COMPUTER_FEATURE_TOO_OLD_VISUAL_SCENE)
        setContent { ComputerFeatureTooOldVisualContent(scene) }
    }
}

private const val CftoServerId = "visual-server"
private const val CftoViewerId = "visual-user"
private const val CftoOneClick = "visual-cfto-one-click"
private const val CftoNoControl = "visual-cfto-no-control"
private const val CftoSystemService = "visual-cfto-system-service"
private const val CftoMinute = 60_000L

private const val CftoBroadcastPolicy =
    """{"eligibility":"eligible","targetVersion":"1.54.0","targetRole":"post_K","migrationClass":"seamless","policyRevision":"rev-1","reasonCode":"eligible"}"""

/** Web `VISUAL_MACHINES`, as `GET /machines` rows. */
private val CftoMachineRows =
    listOf(
        """{"id":"$CftoOneClick","name":"Mac mini","status":"online","statusVersion":1,"apiKeyPrefix":"rk_test","hostname":"mac-mini.local","os":"darwin","runtimes":["antigravity","builtin"],"isComputer":true,"controlledByCurrentUser":true,"computerAttachedByCurrentUser":true,"computerVersion":"1.25.7","daemonVersion":"1.25.7","remoteUpgradeSupported":true,"computerUpgradeAvailable":true,"computerBroadcastPolicy":$CftoBroadcastPolicy,"owner":{"id":"visual-user","name":"olive","displayName":"Olive","avatarUrl":null},"lastHeartbeat":"2026-12-04T07:00:00Z","createdAt":"2026-01-01T00:00:00Z"}""",
        """{"id":"$CftoNoControl","name":"Studio Mac","status":"online","statusVersion":1,"apiKeyPrefix":"rk_test","hostname":"studio-mac.local","os":"darwin","runtimes":["antigravity","builtin"],"isComputer":true,"controlledByCurrentUser":false,"computerAttachedByCurrentUser":false,"computerVersion":"1.52.0","daemonVersion":"1.52.0","remoteUpgradeSupported":true,"computerUpgradeAvailable":true,"computerBroadcastPolicy":$CftoBroadcastPolicy,"owner":{"id":"visual-owner","name":"olive","displayName":"Olive","avatarUrl":null},"lastHeartbeat":"2026-12-04T07:00:00Z","createdAt":"2026-01-01T00:00:00Z"}""",
        """{"id":"$CftoSystemService","name":"Linux Box","status":"online","statusVersion":1,"apiKeyPrefix":"rk_test","hostname":"linux-box.local","os":"linux","runtimes":["antigravity","builtin"],"isComputer":true,"controlledByCurrentUser":true,"computerAttachedByCurrentUser":true,"computerVersion":"1.25.7","daemonVersion":"1.25.7","remoteUpgradeSupported":true,"computerUpgradeAvailable":true,"upgradeScope":{"ok":false,"reason":"system_service"},"computerBroadcastPolicy":$CftoBroadcastPolicy,"owner":{"id":"visual-user","name":"olive","displayName":"Olive","avatarUrl":null},"lastHeartbeat":"2026-12-04T07:00:00Z","createdAt":"2026-01-01T00:00:00Z"}""",
    )

private val CftoComputersState: SharedComputersState by lazy {
    val machines =
        CftoMachineRows.map { row ->
            requireNotNull(parseSyncedComputerRow(Json.parseToJsonElement(row).jsonObject)) { "visual computer row did not parse: $row" }
                .copy(latestComputerVersion = "1.54.0")
        }
    SharedComputersState(
        serverSlices =
            mapOf(
                CftoServerId to
                    SharedComputersServerSlice(
                        machines = machines,
                        machineCount = machines.size,
                        onlineCount = machines.size,
                        latestComputerVersion = "1.54.0",
                        status = SharedComputersLoadStatus.Loaded,
                        hasSnapshot = true,
                    ),
            ),
    )
}

/** Nothing is fetched: the computers are already loaded and an upgrade is never confirmed. */
private object CftoOfflineComputersApi : RaftComputersApi {
    private val none = HomeNetworkResponse(code = 503, bodyText = "")
    override suspend fun machines(serverId: ServerId): HomeNetworkResponse = none
    override suspend fun registerMachine(serverId: ServerId, body: String): HomeNetworkResponse = none
    override suspend fun renameMachine(serverId: ServerId, machineId: String, body: String): HomeNetworkResponse = none
    override suspend fun deleteMachine(serverId: ServerId, machineId: String): HomeNetworkResponse = none
    override suspend fun rotateMachineKey(serverId: ServerId, machineId: String): HomeNetworkResponse = none
    override suspend fun machineWorkspaces(serverId: ServerId, machineId: String): HomeNetworkResponse = none
    override suspend fun runtimeModels(serverId: ServerId, machineId: String, runtime: String): HomeNetworkResponse = none
    override suspend fun deleteMachineWorkspace(serverId: ServerId, machineId: String, directoryName: String): HomeNetworkResponse = none
}

private class CftoUpgradeHost : ComputerFeatureUpgradeHost {
    override fun ensureMachinesLoaded(serverId: String) = Unit

    override suspend fun upgradeComputer(
        serverId: String,
        machineId: String,
        targetVersion: String,
    ): DataResult<SettingsComputerUpgradeRequestSnapshot> = DataResult.Empty(EmptyReason.NoSettingsAvailable)
}

/** Web `prime()`: the viewer (a member) on Team, who controls Mac mini and Linux Box. */
private fun cftoAccess(): MembersRuntimeAccountUsageAccess =
    MembersRuntimeAccountUsageAccess(
        store = SharedRuntimeAccountUsageStore(client = RaftComputersApiClient(CftoOfflineComputersApi), currentIdentity = { null }),
        owner = null,
        serverId = CftoServerId,
        viewer = RuntimeAccountUsageViewer(currentUserId = CftoViewerId, canEditMachines = false),
        computersStateFlow = MutableStateFlow(CftoComputersState),
        computerUpgrade = CftoUpgradeHost(),
    )

private data class CftoAgent(
    val id: String,
    val name: String,
    val runtime: String,
    val model: String,
    val machineId: String,
    val status: AgentStatus,
    val detailKind: String,
    val behaviour: String,
    val featureKind: String,
    val minVersion: String?,
    val currentVersion: String,
)

/** Web `makeAgent` / `makeReadiness` rows and their `agentActivities`, in the case's order. */
private val CftoAgents =
    listOf(
        CftoAgent("visual-cfto-blocked-one-click", "m4-agent", "builtin", "minimax/MiniMax-M4", CftoOneClick, AgentStatus.Offline, "none", "blocked", "builtin_catalog_model", null, "1.52.0"),
        CftoAgent("visual-cfto-blocked-no-control", "shared-m4", "builtin", "minimax/MiniMax-M4", CftoNoControl, AgentStatus.Offline, "none", "blocked", "builtin_catalog_model", null, "1.52.0"),
        CftoAgent("visual-cfto-adv-agy", "agy-agent", "antigravity", "claude-opus-4-6-thinking", CftoOneClick, AgentStatus.Online, "idle", "advisory", "antigravity_model_selection", "1.25.8", "1.25.7"),
        CftoAgent("visual-cfto-adv-open-computer", "agy-sys", "antigravity", "claude-opus-4-6-thinking", CftoSystemService, AgentStatus.Online, "idle", "advisory", "antigravity_model_selection", "1.25.8", "1.25.7"),
        CftoAgent("visual-cfto-adv-builtin-live", "m4-live", "builtin", "minimax/MiniMax-M4", CftoOneClick, AgentStatus.Working, "idle", "advisory", "builtin_catalog_model", null, "1.52.0"),
    )

private fun CftoAgent.readiness(now: Long): AgentReadiness =
    AgentReadiness(
        state = behaviour,
        primary =
            AgentReadinessFact(
                resource = AgentReadinessResource(kind = "model", key = if (runtime == "builtin") "agent:$id" else "shared:$runtime", model = model),
                code = "computer_feature_too_old",
                behaviour = behaviour,
                since = now - 5 * CftoMinute,
                featureKind = featureKind,
                runtime = runtime,
                model = model,
                minVersion = minVersion,
                currentVersion = currentVersion,
                managedByDesktop = false,
            ),
        scope = "agent",
        actor = "computer_owner",
        actorName = "Olive",
    )

@Composable
private fun ComputerFeatureTooOldVisualContent(scene: String) {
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
    val access = remember { cftoAccess() }
    CompositionLocalProvider(
        LocalRaftTimeContextProvider provides timeContextProvider,
        LocalMembersRuntimeAccountUsageAccess provides access,
    ) {
        Box(Modifier.fillMaxSize().background(RaftTheme.colors.layerCanvas)) {
            // Web `<section className="flex w-full flex-col gap-4 px-5 py-4">`.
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
                        .padding(horizontal = 20.dp, vertical = 16.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                if (scene == COMPUTER_FEATURE_TOO_OLD_VISUAL_PICKER) {
                    CftoPickerScene()
                } else {
                    CftoBadgesScene(now, timeContext)
                }
            }
        }
    }
}

@Composable
private fun CftoBadgesScene(now: Long, timeContext: RaftTimeContext) {
    CftoAgents.forEach { agent ->
        val status =
            remember(agent) {
                SharedServerMemberStatus(
                    status = agent.status,
                    presence = agent.status.presence,
                    detailKind = agent.detailKind,
                    runtime = agent.runtime,
                    model = agent.model,
                    external = false,
                    machineId = agent.machineId,
                    readiness = agent.readiness(now),
                ).toRaftAgentStatusIndicatorState(nowEpochMillis = now)
            }
        val member = remember(agent) { MemberProfile(id = MemberId(agent.id), displayName = agent.name, handle = agent.name, kind = MemberKind.Agent) }
        val summary =
            remember(agent) {
                AgentDetailSummary(
                    id = agent.id,
                    name = agent.name,
                    displayName = agent.name,
                    status = "active",
                    runtime = agent.runtime,
                    model = agent.model,
                    executionMode = "byoc",
                    machineId = agent.machineId,
                )
            }
        // Web `rounded-container border border-line-hairline bg-layer-card p-4` around
        // `<AgentStatusBadge showDetail onOpenModelSettings={noop} />`.
        RaftCard(modifier = Modifier.fillMaxWidth()) {
            MembersAgentProfileStatus(
                member = member,
                summary = summary,
                agentStatusObservedState = status,
                agentStatusIndicatorState = status,
                showActivityDetail = true,
                onChangeModel = {},
                onOpenComputer = {},
                timeContext = timeContext,
                itemTop = 0.dp,
                partGap = MembersAgentStatusPartGap,
            )
        }
    }
}

private const val CftoAgySource =
    """{"protocolVersion":1,"runtimeId":"antigravity","schemaVersion":"antigravity.create.v1","sourceId":"model","kind":"select","pointer":"/model","status":"live","defaultValue":"","options":[{"value":"claude-opus-4-6-thinking","label":"Claude Opus 4.6"},{"value":"gemini-3-pro","label":"Gemini 3 Pro"},{"value":"gemini-3-flash","label":"Gemini 3 Flash"}]}"""

/** Web `modelField`: the one optional model select of an Antigravity form, labelled as the app labels it. */
private fun cftoAgyForm(label: String): String =
    """{"protocolVersion":3,"runtimeId":"antigravity","schemaVersion":"antigravity.create.v1","dataSchema":{"type":"object","additionalProperties":false,"required":[],"properties":{"model":{"type":"string","title":"$label","x-optionSource":"model"}}},"uiSchema":{"order":["model"],"localization":{"model":{"label":"$label"}}},"capabilities":{"providerKinds":[],"writeOnlyPointers":[],"forbiddenPointers":[]},"optionSources":{"model":{"protocolVersion":1,"runtimeId":"antigravity","schemaVersion":"antigravity.create.v1","sourceId":"model","kind":"select","pointer":"/model"}},"revision":"visual-cfto"}"""

@Composable
private fun CftoPickerScene() {
    val label = stringResource(Res.string.member_label_model)
    val loaded =
        remember(label) {
            val form = requireNotNull(parseRuntimeFormV2(cftoAgyForm(label))) { "visual antigravity form did not parse" }
            val source = requireNotNull(parseRuntimeFormV2Source(Json.parseToJsonElement(CftoAgySource))) { "visual antigravity model source did not parse" }
            RuntimeFormV2Loaded(form, mapOf("model" to source))
        }
    val values = remember(loaded) { initialRuntimeFormV2Values(loaded.form, loaded.sources) + ("model" to JsonPrimitive("claude-opus-4-6-thinking")) }
    // Web `AGY_TARGET`: Mac mini on 1.25.7, the viewer may manage it.
    val target =
        remember {
            RuntimeModelUpgradeTarget(
                serverId = CftoServerId,
                machineId = CftoOneClick,
                runtimeId = "antigravity",
                computerVersion = "1.25.7",
                canManage = true,
            )
        }
    repeat(2) {
        RaftCard(modifier = Modifier.fillMaxWidth()) {
            RuntimeFormV2Fields(
                loaded = loaded,
                values = values,
                onChange = { _, _ -> },
                errors = emptyMap(),
                serverErrorKeys = emptySet(),
                serverMessage = null,
                editing = false,
                advancedOpen = false,
                onAdvancedOpenChange = {},
                enabled = true,
                upgradeTarget = target,
            )
        }
    }
}
