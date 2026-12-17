package build.raft.app.data

import build.raft.app.RaftCoreInternalApi

import build.raft.app.model.ChannelId
import build.raft.app.model.ServerId
import kotlin.concurrent.Volatile
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * Pairing one Raft channel with a Slack channel from channel settings, the part of the Slack
 * Bridge control plane web EditChannelDialog uses (`ChannelSlackBridgeField`,
 * `applyChannelSlackBridgeSelection`). Contract: botiverse/slock
 * `packages/shared/src/slackBridgeProvisioning.ts` (`slackBridgeProvisioningResponseSchema`,
 * `slackBridgeChannelPairsRequestSchema`, `slackBridgeChannelPairRemovalsRequestSchema`) and
 * `packages/server/src/routes/slackBridge.ts`:
 *
 * - `GET slack-bridge/provisioning` → `{ protocolVersion: 1, snapshot, oauthAuthority }`
 * - `PUT slack-bridge/provisioning/channel-pairs` `{ pairs: [{ raftChannelId, slackChannelId }] }`
 *   (the whole desired set)
 * - `DELETE slack-bridge/provisioning/channel-pairs`
 *   `{ pairs: [{ raftChannelId, slackChannelId, expectedBindingEpoch }] }`
 * - `POST slack-bridge/provisioning/preflight`, then `POST slack-bridge/provisioning/enable`
 *
 * Connecting the Slack workspace itself is an OAuth redirect and stays on the web; channel
 * settings only offers the pick once the workspace is at the `health` stage. Mutations need a
 * server owner or admin; the server refuses anyone else.
 */
@RaftCoreInternalApi const val SLACK_BRIDGE_FEATURE_FLAG_KEY: String = "slack_bridge_v0"

@RaftCoreInternalApi const val SLACK_BRIDGE_STAGE_HEALTH: String = "health"

@RaftCoreInternalApi val SLACK_BRIDGE_REQUIRED_PREFLIGHT_CHECK_IDS: List<String> =
    listOf("oauth", "endpoint", "scope", "audience")

/**
 * Matches server `requireManager` (`slackBridgeProvisioningControlPlane.ts`): only server owners
 * and admins can list unpaired Slack channels or mutate Slack Bridge channel pairs.
 */
@RaftCoreInternalApi fun isSlackBridgeManageRole(role: String?): Boolean {
    val normalized = role?.trim()?.lowercase()
    return normalized == "owner" || normalized == "admin"
}

@Serializable
@RaftCoreInternalApi data class SlackBridgeProvisioningWireResponse(
    val protocolVersion: Int,
    val snapshot: SlackBridgeSnapshotWire,
)

@Serializable
@RaftCoreInternalApi data class SlackBridgeRawHealthBindingWire(
    val id: String = "",
    val state: String = "",
)

@Serializable
@RaftCoreInternalApi data class SlackBridgeRawHealthWire(
    val bindings: List<SlackBridgeRawHealthBindingWire> = emptyList(),
)

@Serializable
@RaftCoreInternalApi data class SlackBridgeSnapshotWire(
    val stage: String,
    val workspaceName: String? = null,
    val slackChannels: List<SlackBridgeSlackChannelWire> = emptyList(),
    val channelPairs: List<SlackBridgeChannelPairWire> = emptyList(),
    val preflight: SlackBridgePreflightWire? = null,
    val rawHealth: SlackBridgeRawHealthWire? = null,
)

@Serializable
@RaftCoreInternalApi data class SlackBridgeSlackChannelWire(
    val id: String,
    val name: String,
    val privacyClass: String? = null,
    val isMember: Boolean? = null,
)

@Serializable
@RaftCoreInternalApi data class SlackBridgeChannelPairWire(
    val raftChannelId: String,
    val slackChannelId: String,
    val bindingEpoch: Long? = null,
    val invalidReason: String? = null,
)

@Serializable
@RaftCoreInternalApi data class SlackBridgePreflightCheckWire(
    val id: String,
    val state: String,
)

@Serializable
@RaftCoreInternalApi data class SlackBridgePreflightWire(
    val state: String,
    val checks: List<SlackBridgePreflightCheckWire> = emptyList(),
) {
    /**
     * Web `isSlackBridgePreflightPassed`: the aggregate state is not authority by itself; enable
     * fails closed unless the closed required check set (`oauth`, `endpoint`, `scope`, `audience`)
     * is present, unique, and entirely passed.
     */
    fun isPassed(): Boolean {
        if (state != "passed") return false
        if (checks.size != SLACK_BRIDGE_REQUIRED_PREFLIGHT_CHECK_IDS.size) return false
        val byId = HashMap<String, String>(checks.size)
        for (check in checks) {
            if (check.id !in SLACK_BRIDGE_REQUIRED_PREFLIGHT_CHECK_IDS || byId.containsKey(check.id)) {
                return false
            }
            byId[check.id] = check.state
        }
        return SLACK_BRIDGE_REQUIRED_PREFLIGHT_CHECK_IDS.all { byId[it] == "passed" }
    }
}

@Serializable
@RaftCoreInternalApi data class SlackBridgeChannelPairBody(val raftChannelId: String, val slackChannelId: String)

@Serializable
@RaftCoreInternalApi data class SlackBridgeChannelPairsRequest(val pairs: List<SlackBridgeChannelPairBody>)

@Serializable
@RaftCoreInternalApi data class SlackBridgeChannelPairRemovalBody(
    val raftChannelId: String,
    val slackChannelId: String,
    val expectedBindingEpoch: Long,
)

@Serializable
@RaftCoreInternalApi data class SlackBridgeChannelPairRemovalsRequest(val pairs: List<SlackBridgeChannelPairRemovalBody>)

/** `POST feature-flags/evaluate` for [SLACK_BRIDGE_FEATURE_FLAG_KEY], platform "web" like the web gate. */
@Serializable
@RaftCoreInternalApi data class SlackBridgeFlagEvaluateBody(
    val serverId: String,
    val keys: List<String> = listOf(SLACK_BRIDGE_FEATURE_FLAG_KEY),
    val platform: String = "web",
)

@Serializable
private data class SlackBridgeFlagEvaluation(val key: String, val enabled: Boolean = false)

@Serializable
private data class SlackBridgeFlagEvaluateResponse(val evaluations: List<SlackBridgeFlagEvaluation> = emptyList())

private val slackBridgeJson = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
}

/** Server-reported reason why an existing Slack channel pair is no longer valid (`slackBridgeProvisioning.ts`). */
enum class SlackBridgePairInvalidReason {
    PrivacyMismatch,
    NotMember,
    ChannelUnavailable,
    ProviderUnavailable,
    ;

    companion object {
        fun fromWire(value: String?): SlackBridgePairInvalidReason? =
            when (value?.trim()?.lowercase()) {
                "privacy_mismatch" -> PrivacyMismatch
                "not_member" -> NotMember
                "channel_unavailable" -> ChannelUnavailable
                "provider_unavailable" -> ProviderUnavailable
                else -> null
            }
    }
}

/** One Slack channel the Raft channel could pair with. */
data class ChannelSlackBridgeOption(
    val slackChannelId: String,
    val name: String,
    /** Web `channelMembershipRequiredOption`: the Raft app is not in the Slack channel yet. */
    val membershipRequired: Boolean,
    /** Web `alreadyPairedOption`: another Raft channel holds it. */
    val pairedElsewhere: Boolean,
    /** Normalized Slack privacy class (`"public"`, `"private"`, or null when unspecified). */
    val privacyClass: String? = null,
)

/** The channel's Slack Bridge pick (web `SlackBridgeEditor`): offered only at the `health` stage. */
data class ChannelSlackBridgeState(
    val options: List<ChannelSlackBridgeOption>,
    /** The Slack channel paired with this Raft channel now; null when not connected. */
    val pairedSlackChannelId: String?,
    /** Non-null when the server marks the existing pair invalid (web `pairNoLongerValid`). */
    val invalidReason: SlackBridgePairInvalidReason? = null,
)

/**
 * Web `ChannelSlackBridgeField` options: all observed Slack channels (cross-visibility pairing is
 * allowed; each option displays its Slack privacy class), marked when it needs the Raft app
 * invited or is paired elsewhere, plus any server-reported `invalidReason` on the current pair.
 */
@RaftCoreInternalApi fun SlackBridgeSnapshotWire.toChannelSlackBridgeState(
    raftChannelId: String,
    visibility: String = "",
): ChannelSlackBridgeState? {
    if (stage != SLACK_BRIDGE_STAGE_HEALTH) return null
    val normalizedRaftChannelId = raftChannelId.trim()
    val pairedBySlackId = channelPairs.associate { it.slackChannelId to it.raftChannelId }
    val currentPair =
        if (normalizedRaftChannelId.isEmpty()) {
            null
        } else {
            channelPairs.firstOrNull { it.raftChannelId == normalizedRaftChannelId }
        }
    return ChannelSlackBridgeState(
        options =
            slackChannels.map { channel ->
                val pairedRaft = pairedBySlackId[channel.id]
                ChannelSlackBridgeOption(
                    slackChannelId = channel.id,
                    name = channel.name,
                    membershipRequired = channel.isMember != true,
                    pairedElsewhere = pairedRaft != null && (normalizedRaftChannelId.isEmpty() || pairedRaft != normalizedRaftChannelId),
                    privacyClass = channel.privacyClass?.trim()?.lowercase()?.takeIf { it == "public" || it == "private" },
                )
            },
        pairedSlackChannelId = currentPair?.slackChannelId,
        invalidReason = SlackBridgePairInvalidReason.fromWire(currentPair?.invalidReason),
    )
}

@RaftCoreInternalApi fun parseSlackBridgeProvisioning(bodyText: String): SlackBridgeSnapshotWire? =
    runCatching {
        slackBridgeJson.decodeFromString(SlackBridgeProvisioningWireResponse.serializer(), bodyText)
            .takeIf { it.protocolVersion == 1 }
            ?.snapshot
    }.getOrNull()

@RaftCoreInternalApi fun parseSlackBridgeFlagEnabled(bodyText: String): Boolean =
    runCatching {
        slackBridgeJson.decodeFromString(SlackBridgeFlagEvaluateResponse.serializer(), bodyText)
            .evaluations
            .firstOrNull { it.key == SLACK_BRIDGE_FEATURE_FLAG_KEY }
            ?.enabled == true
    }.getOrDefault(false)

@RaftCoreInternalApi fun encodeSlackBridgeChannelPairs(pairs: List<SlackBridgeChannelPairBody>): String =
    slackBridgeJson.encodeToString(SlackBridgeChannelPairsRequest.serializer(), SlackBridgeChannelPairsRequest(pairs))

@RaftCoreInternalApi fun encodeSlackBridgeChannelPairRemoval(removal: SlackBridgeChannelPairRemovalBody): String =
    slackBridgeJson.encodeToString(
        SlackBridgeChannelPairRemovalsRequest.serializer(),
        SlackBridgeChannelPairRemovalsRequest(listOf(removal)),
    )

@RaftCoreInternalApi fun encodeSlackBridgeFlagEvaluate(serverId: ServerId): String =
    slackBridgeJson.encodeToString(SlackBridgeFlagEvaluateBody.serializer(), SlackBridgeFlagEvaluateBody(serverId.value))

@RaftCoreInternalApi const val SLACK_BRIDGE_PREFLIGHT_FAILED = "slack_bridge_preflight_failed"
@RaftCoreInternalApi const val SLACK_BRIDGE_BINDING_UNAVAILABLE = "slack_bridge_binding_coordinates_unavailable"

/**
 * #587 sites 10 & 11 (slock #16506): each `GET slack-bridge/provisioning` makes the server call
 * Slack on the bot's shared quota. Share one 1-minute floor across the app session so opening the
 * Slack channel menu or returning to foreground reads at most once per minute.
 */
@RaftCoreInternalApi const val SLACK_BRIDGE_READ_FLOOR_MILLIS: Long = 60_000L

/** Upper bound on one Slack channel list read so a hung request fails instead of locking Retry. */
@RaftCoreInternalApi const val SLACK_BRIDGE_CHECK_TIMEOUT_MILLIS: Long = 30_000L

@RaftCoreInternalApi object SlackBridgeReadFloor {
    @Volatile
    private var lastReadAtMillis: Long? = null

    fun waitRemainingMillis(nowMillis: Long = defaultNowMillis()): Long {
        val last = lastReadAtMillis ?: return 0L
        return (last + SLACK_BRIDGE_READ_FLOOR_MILLIS - nowMillis).coerceAtLeast(0L)
    }

    fun noteRead(nowMillis: Long = defaultNowMillis()) {
        lastReadAtMillis = nowMillis
    }

    @RaftCoreInternalApi fun resetForTest() {
        lastReadAtMillis = null
    }
}

@RaftCoreInternalApi class SlackBridgeChannelPairingRepository(
    private val networkClient: RaftNetworkClient,
    private val serverId: ServerId,
) {
    /** The flag, then the snapshot; null when the bridge is off, unreachable or not at `health`. */
    suspend fun loadState(channelId: ChannelId, visibility: String): ChannelSlackBridgeState? {
        if (!flagEnabled()) return null
        val snapshot = (load() as? DataResult.Content)?.data ?: return null
        return snapshot.toChannelSlackBridgeState(channelId.value, visibility)
    }

    /**
     * Reads `GET slack-bridge/provisioning` directly and returns its [DataResult] so callers
     * (`ChannelSlackBridgeReadController`, slock #16506) can distinguish success vs failure.
     */
    suspend fun refreshState(channelId: ChannelId, visibility: String): DataResult<ChannelSlackBridgeState?> =
        when (val loaded = load()) {
            is DataResult.Content -> DataResult.Content(loaded.data.toChannelSlackBridgeState(channelId.value, visibility))
            is DataResult.Error -> loaded
            is DataResult.NoPermission -> loaded
            is DataResult.Empty -> loaded
        }

    /**
     * Web `applyChannelSlackBridgeSelection` on a fresh snapshot: nothing when the pick is
     * unchanged; else remove the channel's current pair (by its binding epoch), then, for a new
     * pick, save the whole set plus the new pair, run preflight (it must pass) and enable.
     */
    suspend fun apply(
        channelId: ChannelId,
        visibility: String,
        selectedSlackChannelId: String?,
        ensureEnabled: Boolean = false,
    ): DataResult<ChannelSlackBridgeState?> {
        var snapshot =
            when (val loaded = load()) {
                is DataResult.Content -> loaded.data
                is DataResult.Error ->
                    return DataResult.Error(
                        loaded.error.copy(
                            code = loaded.error.code.ifBlank { "slack_bridge_load_failed" },
                        )
                    )
                is DataResult.NoPermission -> return loaded
                is DataResult.Empty -> return failure("slack_bridge_load_failed")
            }
        val currentPair = snapshot.channelPairs.firstOrNull { it.raftChannelId == channelId.value }
        val samePair = currentPair?.slackChannelId == selectedSlackChannelId
        // A newly added pair can leave `stage == "health"` when another channel is already active
        // while `rawHealth.bindings` still holds a `paused` binding waiting on preflight/enable.
        val hasPausedBinding =
            snapshot.rawHealth?.bindings?.any { it.state.equals("paused", ignoreCase = true) } == true
        if (
            (samePair && snapshot.stage == SLACK_BRIDGE_STAGE_HEALTH && !hasPausedBinding && !ensureEnabled) ||
            (currentPair == null && selectedSlackChannelId == null)
        ) {
            return DataResult.Content(snapshot.toChannelSlackBridgeState(channelId.value, visibility))
        }
        if (currentPair != null && !samePair) {
            val epoch = currentPair.bindingEpoch ?: return failure(SLACK_BRIDGE_BINDING_UNAVAILABLE)
            snapshot =
                mutate("DELETE", "slack-bridge/provisioning/channel-pairs") {
                    encodeSlackBridgeChannelPairRemoval(
                        SlackBridgeChannelPairRemovalBody(currentPair.raftChannelId, currentPair.slackChannelId, epoch)
                    )
                }.contentOrReturn { return it }
        }
        if (selectedSlackChannelId != null) {
            if (!samePair) {
                val pairs =
                    snapshot.channelPairs.map { SlackBridgeChannelPairBody(it.raftChannelId, it.slackChannelId) } +
                        SlackBridgeChannelPairBody(channelId.value, selectedSlackChannelId)
                mutate("PUT", "slack-bridge/provisioning/channel-pairs") { encodeSlackBridgeChannelPairs(pairs) }
                    .contentOrReturn { return it }
            }
            val preflight = mutate("POST", "slack-bridge/provisioning/preflight") { null }.contentOrReturn { return it }
            if (preflight.preflight?.isPassed() != true) return failure(SLACK_BRIDGE_PREFLIGHT_FAILED)
            snapshot = mutate("POST", "slack-bridge/provisioning/enable") { null }.contentOrReturn { return it }
        }
        return DataResult.Content(snapshot.toChannelSlackBridgeState(channelId.value, visibility))
    }

    private suspend fun flagEnabled(): Boolean {
        val response =
            call {
                networkClient.request(
                    priority = DataRequestPriority.Visible,
                    path = "feature-flags/evaluate",
                    method = "POST",
                    serverIdOverride = serverId,
                    bodyText = encodeSlackBridgeFlagEvaluate(serverId),
                )
            } ?: return false
        if (!response.isSuccessful) return false
        return response.bodyText?.let(::parseSlackBridgeFlagEnabled) == true
    }

    private suspend fun load(): DataResult<SlackBridgeSnapshotWire> {
        SlackBridgeReadFloor.noteRead()
        return mutate("GET", "slack-bridge/provisioning", priority = DataRequestPriority.Visible) { null }
    }

    private suspend fun mutate(
        method: String,
        path: String,
        priority: DataRequestPriority = DataRequestPriority.Foreground,
        body: () -> String?,
    ): DataResult<SlackBridgeSnapshotWire> {
        val response =
            call {
                networkClient.request(
                    priority = priority,
                    path = path,
                    method = method,
                    serverIdOverride = serverId,
                    bodyText = body(),
                )
            } ?: return failure("slack_bridge_network", retryable = true)
        if (!response.isSuccessful) {
            if (response.code <= 0) {
                return DataResult.Error(
                    ScreenError(
                        code = "slack_bridge_http_0",
                        retryable = true,
                        serverMessage = null,
                        serverCode = null,
                        traceId = null,
                    )
                )
            }
            val envelope = response.parseHttpErrorEnvelope()
            val normalizedServerCode = envelope?.serverCode?.trim()?.lowercase()
            val isAuthError =
                response.code == 401 ||
                    normalizedServerCode == "unauthorized" ||
                    normalizedServerCode.isAuthSessionErrorCode()
            val code =
                when {
                    isAuthError -> "auth_required"
                    response.code >= 500 -> "slack_bridge_http_${response.code}"
                    else -> envelope?.serverCode ?: "slack_bridge_http_${response.code}"
                }
            val serverMessage =
                if (isAuthError || response.code >= 500) {
                    null
                } else {
                    envelope?.serverMessage
                }
            return DataResult.Error(
                ScreenError(
                    code = code,
                    retryable = response.code == 429 || response.code >= 500,
                    serverMessage = serverMessage,
                    serverCode = envelope?.serverCode,
                    traceId = response.traceId,
                )
            )
        }
        val snapshot = response.bodyText?.let(::parseSlackBridgeProvisioning) ?: return failure("network_parse_failed", traceId = response.traceId)
        return DataResult.Content(snapshot)
    }

    private suspend fun call(block: suspend () -> HomeNetworkResponse): HomeNetworkResponse? =
        try {
            block()
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (_: Throwable) {
            null
        }

    private fun <T> failure(code: String, retryable: Boolean = false, traceId: String? = null): DataResult<T> =
        DataResult.Error(ScreenError(code = code, retryable = retryable, traceId = traceId))
}

private inline fun <T> DataResult<T>.contentOrReturn(onFailure: (DataResult<Nothing>) -> Nothing): T =
    when (this) {
        is DataResult.Content -> data
        is DataResult.Error -> onFailure(this)
        is DataResult.NoPermission -> onFailure(this)
        is DataResult.Empty -> onFailure(this)
    }

/** The control plane answers `{ ok: false, code, error? }` (e.g. `slack_bridge_disabled`). */
@RaftCoreInternalApi fun slackBridgeErrorCode(bodyText: String?): String? =
    parseHttpErrorEnvelope(bodyText)?.serverCode
