package build.raft.app.data

import build.raft.app.RaftCoreInternalApi

import build.raft.app.model.parseRaftTimestampEpochMillisOrNull
import kotlinx.atomicfu.atomic
import kotlinx.atomicfu.update
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.KeepGeneratedSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.JsonTransformingSerializer
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.Json

private const val ActionCardMetadataPrefix = "actionCard."

private val threadActionCardJson = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
    coerceInputValues = true
}

@Serializable
@RaftCoreInternalApi data class ThreadActionCard(
    val type: String,
    val state: String = "prepared",
    val name: String = "",
    val description: String? = null,
    val visibility: String? = null,
    val channel: String? = null,
    val suggestedComputer: String? = null,
    val requiredComputer: String? = null,
    /**
     * `agent:create`: the runtime the Create Agent dialog starts on, as the preparing agent's
     * suggestion (wire `action.suggestedRuntime`, optional). Read leniently: absent, blank or not a
     * string is none. A suggestion only; the person still picks.
     */
    val suggestedRuntime: String? = null,
    /**
     * `agent:create`: the model the Create Agent dialog starts on (wire `action.suggestedModel`, optional,
     * slock #18872). Read leniently: a trimmed string of 1-200 characters, else none. Applied only where
     * the chosen computer + runtime list it ([applyCreateAgentSuggestedModel]).
     */
    val suggestedModel: String? = null,
    /**
     * `agent:create`: the reasoning effort the dialog starts on (wire `action.suggestedEffort`, optional).
     * One of [CreateAgentSuggestedEfforts]; an id this app does not know reads as none, never an error.
     */
    val suggestedEffort: String? = null,
    /**
     * `agent:create`: non-secret environment variables proposed by the preparing agent
     * (wire `action.suggestedEnvVars`, botiverse/slock #16341). Shown open and editable in the
     * Create agent dialog; config directories start unticked with a warning.
     */
    val suggestedEnvVars: Map<String, String> = emptyMap(),
    /** `agent:create`: optional hosting preference (`"computer"` or `"antiproton"`). */
    val hosting: String? = null,
    /** `agent:create`: optional hosted model id when [hosting] is `"antiproton"`. */
    val model: String? = null,
    val humans: List<String> = emptyList(),
    val agents: List<String> = emptyList(),
    val initialHumans: List<String> = emptyList(),
    val initialAgents: List<String> = emptyList(),
    val draftHint: String? = null,
    val executedAt: String? = null,
    val executedByUserName: String? = null,
    /**
     * Who executed the card (wire `executedByUserId`). Read only to tell whether the viewer is the
     * sender (a done `feedback:submit` card's "View in Settings", S0.3). Carried by both the REST
     * and the canonical V2 paths (manifest v9, #3739); when absent, the App treats the viewer as not
     * the sender.
     */
    val executedByUserId: String? = null,
    val resultKind: String? = null,
    /** `prepared-request` result (`outcome: "declined"` / `"approved"` / `"changed_since_prepared"`, slock `isDeclinedActionCard`). */
    val resultOutcome: String? = null,
    /** `prepared-request` result `note` (`"agent_archived"`, `"agent_name_taken"`, `"not_running"`, slock #20373). */
    val resultNote: String? = null,
    val resultId: String? = null,
    /** `agent-migration` result: the target computer id the agent started moving to. */
    val resultTargetMachineId: String? = null,
    /** `agent:migrate_batch` (`slock #17520`): batch id (`action.batchId` or `result.batchId`). */
    val batchId: String? = null,
    /** `agent-migration-batch` result state (`running`, `completed`, `stopped_on_failure`, `cancelled`). */
    val resultBatchState: String? = null,
    /** `product-feedback` result (S0.3): the Hands ticket id, and the Hands app it was filed into (wire `source`). */
    val resultTicketId: String? = null,
    val resultSource: String? = null,
    val resultName: String? = null,
    val resultChannelName: String? = null,
    val resultAddedHumanIds: List<String> = emptyList(),
    val resultAddedAgentIds: List<String> = emptyList(),
    val requestId: String? = null,
    val agentId: String? = null,
    val agentName: String? = null,
    /** `integration:connect_mcp`: the MCP App id (`action.mcpServerId` or `result.mcpServerId`). */
    val mcpServerId: String? = null,
    val clientId: String? = null,
    val clientKey: String? = null,
    val clientName: String? = null,
    /**
     * `integration:install_marketplace_app`: SHA-256 hex of the raw publisher-controlled app name
     * at prepare time (wire `action.clientNameSha256`, slock #13217). Compared against the live
     * Marketplace record's raw name before allowing Install.
     */
    val clientNameSha256: String? = null,
    val scopes: List<String> = emptyList(),
    /**
     * `integration:install_marketplace_app`: the app's login scopes and data groups the server
     * bound to the card at prepare time (wire `installScopes` / `installGroups`, audit V-85).
     * Installing approves exactly these. Null (absent on the wire) is a card prepared before the
     * binding existed, which can't be installed; an empty list is "none".
     */
    val installScopes: List<String>? = null,
    val installGroups: List<String>? = null,
    /**
     * `integration:install_marketplace_app` with app prompt-text consent (slock #proj-apps task
     * #4): the app's prompt-text revision the server bound to the card (wire
     * `installTextRevisionId`) and its raw text (wire `installText`). Installing confirms exactly
     * this revision, so the confirmation must show it.
     */
    val installTextRevisionId: String? = null,
    val installText: ThreadActionCardInstallText? = null,
    /** `integration:recover_app_owner`: the agent id that becomes the app's owner. */
    val targetAgent: String? = null,
    val metadataItems: List<ThreadActionCardMetadataItem> = emptyList(),
    val presentationTitle: String? = null,
    val presentationConfirmLabel: String? = null,
    val presentationWarning: String? = null,
    val genericApprovalAllowed: Boolean = false,
    /**
     * The card's own server (wire `sourceServerId`, fixed at prepare time). In a joint channel it
     * can differ from the server the card is viewed in.
     */
    val sourceServerId: String? = null,
    /** Display name of [sourceServerId] at prepare time (wire `targetServerName`): "Acts on <name>". */
    val targetServerName: String? = null,
    /**
     * The card's optimistic credential (wire `confirmationVersion`): sent back as
     * `expectedConfirmationVersion` when it is run, so a card converted meanwhile is refused.
     */
    val confirmationVersion: Int? = null,
    /**
     * Wire `presentation.card` (`action-card.v1`) exactly as the server sent it, kept only when the
     * contract's read parse accepts it. The server's JSON, not the parsed card written back: a read
     * card may hold `unsupported` markers, which the contract refuses as input.
     */
    val presentationCardJson: String? = null,
    /**
     * The card's deadline (wire top-level `expiresAt`, RFC 3339 UTC, served only, never stored;
     * slock #13254): on every `prepared` card, prepared + 30 days or the type's own deadline (a
     * question card, a seat request, a human-started plan upgrade); absent without one. A 30-day
     * card past it is served `expired` and still carries it: it dates the "Expired on" line. Past
     * it on the client clock the App draws non-question cards expired too ([expiredAsOf]); a
     * `prepared` `question:ask` card's expiry is soft ([isQuestionCardPastDeadline], slock #18039),
     * drawn Expired while staying answerable and closeable. The server's 409 is final.
     */
    val expiresAt: String? = null,
    /**
     * Who asked for the card (wire `requesterUserId`): a person's request (a seat or Pro request,
     * web person card), whose expired line is "No owner answered within 7 days".
     */
    val requesterUserId: String? = null,
    /**
     * The agent that prepared the card (wire `requesterAgentId`; slock #16341): names the proposer
     * for `agent:create`'s `suggestedEnvVars` when visible in this viewer's server roster.
     */
    val requesterAgentId: String? = null,
    /**
     * `question:ask`: the person it asks (wire `action.addressee`, `{kind:"user", userId, handle}`,
     * set by the server at prepare). Null with [questionAsksAnyone] false: the server sent no
     * addressee (an older card), so the App treats every viewer as asked and lets the server decide.
     */
    val questionAddresseeUserId: String? = null,
    /** The asked person's handle as the server stored it: a name of last resort, never preferred to the member's display name. */
    val questionAddresseeHandle: String? = null,
    /** `question:ask` asked of anyone in the channel (wire `action.addressee.kind == "anyone"`). */
    val questionAsksAnyone: Boolean = false,
    /**
     * `question:ask`: each question's kind (`single`, `multiple`, `text`) and option count (wire
     * `action.questions`). An answered card's spec keeps no form, so this is all that says it asked one
     * short single choice ([questionCardLayout]).
     */
    val questions: List<ThreadActionCardQuestion> = emptyList(),
    /**
     * `question:ask`: how long the card waited for its answer (wire `action.expiresInMinutes`); the
     * expired line says it ("didn't answer within 3 days"). Null on a card that has none.
     */
    val questionExpiresInMinutes: Int? = null,
    /** `question:ask`: the agent paged its questions (wire `action.pages` present); the server never places such a card inline. */
    val questionHasPages: Boolean = false,
    /**
     * `question:ask` (served only, never stored; slock #16473): true when the server supports
     * closing this prepared question card without answering (`POST /api/actions/:messageId/close`).
     * False on older servers and non-prepared cards so the client never renders a close button that
     * would fail.
     */
    val answererCanClose: Boolean = false,
    /** `question:ask`: when a person closed the card without answering (wire `closedAt`, ISO UTC; slock #16473). */
    val closedAt: String? = null,
    /**
     * `question:ask`: who closed the card without answering (wire `closedBy`, `{ userId, handle }`;
     * slock #16473). A closed card is served as `state = "expired"` with `closedBy` for older
     * clients, or `state = "closed"` directly; presence of [closedBy] tells a closed card apart
     * from an expiry.
     */
    val closedBy: ThreadActionCardClosedBy? = null,
    /**
     * `question:ask`: the person's message this card was withdrawn as handled by (wire `handledBy`,
     * `{ messageId, userId, handle, inCardThread }`; slock #17265). Set only when `state = "withdrawn"`.
     */
    val handledBy: ThreadActionCardHandledBy? = null,
    /** `seats:add`: seat count recorded when the card was prepared (wire `action.seats`). */
    val seatsAddCount: Int? = null,
    /**
     * `seats:add`: what the seat request is for (wire `action.purpose`, slock #16449, #16453).
     * Counted under the card's server's pricing returned by `GET /actions/:id/seat-request`.
     */
    val seatsAddPurpose: SeatsAddPurpose? = null,
    /**
     * `channel:invite_external` (slock #16530, #16671): how many addresses the agent prepared on
     * the card (wire `action.addresses`, 0..20; 0 means connect servers only). The addresses
     * themselves never ride on the message; they are read on button click via
     * `GET /api/actions/:messageId/external-invite-addresses`.
     */
    val externalInviteAddresses: Int? = null,
    /** `external-invites` result (slock #16530, #16671): address count recorded when a
     * `channel:invite_external` card was marked executed (wire `result.addresses`). When 0, the
     * frame hides the result line so it never shows "0 addresses on the card".
     */
    val resultAddresses: Int? = null,
    /**
     * `marketplace-app-installation` result: post-install setup URL (wire `result.setupUrl`).
     * Validated by the caller with `isSafeOAuthReturnUrl` before rendering "Continue setup".
     */
    val resultSetupUrl: String? = null,
    /**
     * `seats:add` outcome recorded on a completed seat request card (wire `seatOutcome`),
     * shown on its own line under who executed it.
     */
    val seatOutcome: ThreadActionCardSeatOutcome? = null,
    /**
     * `agent:create_external` (botiverse/slock #18640, #raft-architecture:#64): who the card asks
     * to run the new agent (wire `action.runBy`, `proposer` (default) or `human`). Null when absent.
     */
    val externalAgentRunBy: String? = null,
    /** `agent:create_external`: the channels the new agent joins (wire `action.channels`, UUIDs, at most 10). */
    val externalAgentChannels: List<String> = emptyList(),
    /** `external-agent` result: who runs the agent as confirmed (`proposer` or `human`). */
    val resultRunBy: String? = null,
    /** `external-agent` result: the channels the agent joined. */
    val resultChannelIds: List<String> = emptyList(),
    /** `external-agent` result: where the login handoff stands (`waiting`, `claimed`, `cancelled`, `expired`). */
    val resultLogin: String? = null,
    /** `external-agent` result: until when the proposer may claim the login (ISO UTC). */
    val resultLoginClaimExpiresAt: String? = null,
) {
    /**
     * The card described as data ([parseActionCardSpec]), or null: no `presentation.card`, or one
     * this App cannot read, and the legacy presentation fields above are shown. Strip it with
     * [stripActionCardSpec] before rendering; entities without a `serverId` live on
     * [sourceServerId] ([ActionCardSpecEntityRef.serverIdOr]). Not rendered yet (A2).
     */
    val presentationCard: ActionCardSpecCard? by lazy { presentationCardJson?.let(::cachedActionCardSpec) }

    val isPrepared: Boolean
        get() = state.equals("prepared", ignoreCase = true)

    val isExecuted: Boolean
        get() = state.equals("executed", ignoreCase = true)

    /** Wire `frozen`: its channel is being converted; nobody can run it until that ends. */
    val isFrozen: Boolean
        get() = state.equals("frozen", ignoreCase = true)

    /** Wire `reconfirm_required`: something changed since it was prepared; it waits on Reconfirm. */
    val needsReconfirmation: Boolean
        get() = state.equals("reconfirm_required", ignoreCase = true)

    /**
     * Wire `declined`, or wire `expired` with a `prepared-request` `declined` result (shared
     * `isDeclinedActionCard`, RFC 085 §4.4): a person declined the card without running it.
     * Recognized generically by state/result so future declinable card types need no client whitelist.
     */
    val isDeclined: Boolean
        get() =
            state.equals("declined", ignoreCase = true) ||
                (state.equals("expired", ignoreCase = true) &&
                    resultKind.equals("prepared-request", ignoreCase = true) &&
                    resultOutcome.equals("declined", ignoreCase = true))

    /**
     * Wire `closed`, or wire `expired` with [closedBy] (shared `isClosedActionCard`, slock #16473,
     * #16530): a person who could act on the card closed or declined it without running it.
     * Recognized generically by state/[closedBy] so future closeable card types need no client whitelist.
     */
    val isClosed: Boolean
        get() =
            state.equals("closed", ignoreCase = true) ||
                (state.equals("expired", ignoreCase = true) && closedBy != null)

    /** Wire `expired`: past its deadline without running (a 30-day card, a question, a seat request). */
    val isExpired: Boolean
        get() = state.equals("expired", ignoreCase = true) && !isClosed && !isDeclined

    /**
     * Wire `expired` on a `request:prepare` card that can never run as prepared (slock #20373:
     * `result.kind = "prepared-request"`, `result.outcome = "changed_since_prepared"`, and a
     * non-blank `result.note` such as `agent_archived` or `agent_name_taken`). Drawn with Closed
     * status instead of Expired while leaving [isClosed] false so it does not render a "Closed by"
     * line and instead surfaces the server's `presentation.card.result` reason directly.
     */
    val isUnrunnablePreparedRequest: Boolean
        get() =
            isPreparedRequestAction &&
                isExpired &&
                resultKind.equals("prepared-request", ignoreCase = true) &&
                resultOutcome.equals("changed_since_prepared", ignoreCase = true) &&
                !resultNote.isNullOrBlank()

    /**
     * Wire `withdrawn` (`raft action withdraw`): its agent took it back. Recognized generically by
     * state so future withdrawable card types need no client whitelist.
     */
    val isWithdrawn: Boolean
        get() = state.equals("withdrawn", ignoreCase = true)

    /**
     * Wire `withdrawn` with [handledBy] (slock #17265): a `question:ask` card its agent withdrew
     * as handled by a person's message. Still counts as [isWithdrawn], [hasEnded], and [isTerminalState].
     */
    val isHandled: Boolean
        get() = type.equals(QuestionAskActionCardType, ignoreCase = true) && isWithdrawn && handledBy != null

    /** Any wire state this build does not know: treated as ended and view-only (never open/Prepared). */
    val isUnknownState: Boolean
        get() = !isPrepared && !isExecuted && !isFrozen && !needsReconfirmation && !isExpired && !isWithdrawn && !isClosed && !isDeclined

    /** Ended without running ([isExpired], [isWithdrawn], [isClosed], [isDeclined], or [isUnknownState]): folded, no button changes it any more. */
    val hasEnded: Boolean
        get() = isExpired || isWithdrawn || isClosed || isDeclined || isUnknownState
}

/** Who closed a `question:ask` card without answering (wire `closedBy`, slock #16473). */
@Serializable
@RaftCoreInternalApi data class ThreadActionCardClosedBy(
    val userId: String? = null,
    val handle: String? = null,
)

/**
 * The person's message a `question:ask` card was withdrawn as handled by (wire `handledBy`,
 * slock #17265): that message's id, its sender (id and handle, as [ThreadActionCardClosedBy]),
 * and whether it lives in the card's own thread (else in the card's conversation).
 */
@Serializable
@RaftCoreInternalApi data class ThreadActionCardHandledBy(
    val messageId: String,
    val userId: String,
    val handle: String,
    val inCardThread: Boolean = false,
)

@RaftCoreInternalApi const val QuestionAskActionCardType = "question:ask"

/** An agent-prepared request card (RFC 085, wire `action.type`): only the named addressee decides it. */
@RaftCoreInternalApi const val PreparedRequestActionCardType = "request:prepare"

@RaftCoreInternalApi val ThreadActionCard.isPreparedRequestAction: Boolean
    get() = type.equals(PreparedRequestActionCardType, ignoreCase = true)

/** A seat request (web person card `seats:add`): no owner answered within its 7 days once expired. */
@RaftCoreInternalApi const val SeatsAddActionCardType = "seats:add"

/** A Pro plan upgrade request (wire `action.type`): auto-marks Done once the server leaves Free. */
@RaftCoreInternalApi const val PlanUpgradeActionCardType = "plan:upgrade"

/**
 * What came of a completed `seats:add` request (wire `seatOutcome`, slock `SeatRequestOutcome`).
 * Unknown kinds or purposes are ignored leniently so newer server outcomes never break the card.
 */
@Serializable
@RaftCoreInternalApi sealed interface ThreadActionCardSeatOutcome {
    @Serializable
    @kotlinx.serialization.SerialName("invites")
    data class Invites(val sent: Int, val failed: Int) : ThreadActionCardSeatOutcome

    @Serializable
    @kotlinx.serialization.SerialName("promoted")
    data class Promoted(val name: String, val role: String) : ThreadActionCardSeatOutcome

    @Serializable
    @kotlinx.serialization.SerialName("ready_agent_create")
    data class ReadyAgentCreate(val name: String) : ThreadActionCardSeatOutcome

    @Serializable
    @kotlinx.serialization.SerialName("ready_assistant_create")
    data object ReadyAssistantCreate : ThreadActionCardSeatOutcome

    @Serializable
    @kotlinx.serialization.SerialName("ready_invite")
    data class ReadyInvite(val count: Int) : ThreadActionCardSeatOutcome

    @Serializable
    @kotlinx.serialization.SerialName("ready_member_promote")
    data class ReadyMemberPromote(val name: String, val role: String) : ThreadActionCardSeatOutcome

    @Serializable
    @kotlinx.serialization.SerialName("ready_join")
    data object ReadyJoin : ThreadActionCardSeatOutcome

    @Serializable
    @kotlinx.serialization.SerialName("requester_cannot")
    data object RequesterCannot : ThreadActionCardSeatOutcome

    @Serializable
    @kotlinx.serialization.SerialName("not_needed")
    data object NotNeeded : ThreadActionCardSeatOutcome
}

/**
 * Copy variant when a `plan:upgrade` card is already satisfied because the card's server left the
 * Free plan (web `useUpgradeCardPastFree`).
 */
@RaftCoreInternalApi enum class UpgradeCardPastFreeLine {
    /** Server is on `pro`: "Upgraded to Pro". */
    Pro,

    /** Server is on another non-free plan (e.g. founder/partner): "No longer limited by the Free plan". */
    NotFree,
}

/**
 * Pure frame derivation matching web `useUpgradeCardPastFree`: returns the satisfied-upgrade line
 * when this is a `plan:upgrade` card on the viewer's own server (not cross-server read-only) and
 * [currentServerPlan] is a known non-`free` plan. Nothing is written to the card; if the server
 * returns to `free`, the card reverts to open automatically.
 */
@RaftCoreInternalApi fun ThreadActionCard.upgradeCardPastFreeLine(
    viewerServerId: String?,
    currentServerPlan: String?,
): UpgradeCardPastFreeLine? {
    if (!type.equals(PlanUpgradeActionCardType, ignoreCase = true)) return null
    val source = sourceServerId?.trim()?.takeIf { it.isNotEmpty() }
    val viewer = viewerServerId?.trim()?.takeIf { it.isNotEmpty() }
    if (source != null && viewer != null && source != viewer) return null
    val plan = currentServerPlan?.trim()?.lowercase()?.takeIf { it.isNotEmpty() } ?: return null
    if (plan == "free") return null
    return if (plan == "pro") UpgradeCardPastFreeLine.Pro else UpgradeCardPastFreeLine.NotFree
}

/**
 * Post-install setup URL for a completed `integration:install_marketplace_app` card (web
 * `installedAppSetupUrl`): non-null only when executed with a `marketplace-app-installation` result
 * whose `setupUrl` passes [isSafeUrl] (`isSafeOAuthReturnUrl`).
 */
@RaftCoreInternalApi fun ThreadActionCard.installedAppSetupUrl(isSafeUrl: (String) -> Boolean): String? {
    if (!isExecuted || !isInstallMarketplaceAppAction()) return null
    if (resultKind != "marketplace-app-installation") return null
    val url = resultSetupUrl?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    return url.takeIf(isSafeUrl)
}

/**
 * Every action card type this build knows (mirror of `botiverse/slock` `packages/shared/src/actionCards.ts`
 * `STORED_ACTION_CARD_ACTION_TYPES`). Used by the view-only unreadable-spec fallback (`ThreadActionCardView`)
 * to tell a known retired/unbuildable type ("no longer available") apart from a newer unknown type
 * ("update to see it").
 */
@RaftCoreInternalApi val STORED_ACTION_CARD_ACTION_TYPES: Set<String> =
    setOf(
        "channel:create",
        "agent:create",
        "channel:add_member",
        "integration:approve_agent_login",
        "integration:install_marketplace_app",
        "integration:register_app",
        "integration:update_app_registration",
        "integration:recover_app_owner",
        "integration:connect_mcp",
        "feedback:submit",
        "plan:upgrade",
        "channel:invite_external",
        "agent:migrate",
        "agent:migrate_batch",
        "question:ask",
        "seats:add",
        "agent:approve_call",
        "assistant:owner_action",
        "request:prepare",
    )

/** [ThreadActionCard.expiresAt] as epoch millis; null when absent or unreadable. */
@RaftCoreInternalApi fun ThreadActionCard.expiresAtEpochMillis(): Long? = parseRaftTimestampEpochMillisOrNull(expiresAt)

/** Whether the client clock ([nowMillis]) is past a `prepared` card's [ThreadActionCard.expiresAt]. */
private fun ThreadActionCard.isPastServedDeadline(nowMillis: Long): Boolean {
    if (!state.equals("prepared", ignoreCase = true)) return false
    val deadline = expiresAtEpochMillis() ?: return false
    return nowMillis > deadline
}

/**
 * Whether [this] is a `question:ask` card still `prepared` past its [ThreadActionCard.expiresAt]
 * (web `isQuestionCardPastDeadline`, slock #18039 / #triage:#763): its expiry is soft, so the
 * header shows Expired and the card says it can still be answered, while keeping its answer and
 * close controls active.
 */
@RaftCoreInternalApi fun ThreadActionCard.isQuestionCardPastDeadline(nowMillis: Long): Boolean =
    type.equals(QuestionAskActionCardType, ignoreCase = true) && isPastServedDeadline(nowMillis)

/**
 * Whether the client clock ([nowMillis]) hard-ends a `prepared` card past its
 * [ThreadActionCard.expiresAt] (web `isActionCardShownExpired`). Never true for a `question:ask`
 * card still `prepared`: its expiry is soft ([isQuestionCardPastDeadline], slock #18039). The
 * client clock decides only whether buttons show and dialogs open; the server's 409 is final.
 */
@RaftCoreInternalApi fun ThreadActionCard.isPastExpiry(nowMillis: Long): Boolean {
    if (type.equals(QuestionAskActionCardType, ignoreCase = true)) return false
    return isPastServedDeadline(nowMillis)
}

/** [this] as it is drawn at [nowMillis]: `expired` once past [ThreadActionCard.expiresAt] (never a `prepared` `question:ask` card, whose expiry is soft), else unchanged. */
@RaftCoreInternalApi fun ThreadActionCard.expiredAsOf(nowMillis: Long): ThreadActionCard =
    if (isPastExpiry(nowMillis)) copy(state = "expired") else this

/**
 * [this] after the server refused it as expired (409 `ACTION_CARD_EXPIRED`, whose body has no
 * date): `expired`, dated by its own [ThreadActionCard.expiresAt] when it has one, else undated.
 * A done or ended card stays as it is.
 */
@RaftCoreInternalApi fun ThreadActionCard.markedExpired(): ThreadActionCard =
    if (isExecuted || hasEnded) this else copy(state = "expired")

/**
 * The server's 409 codes for a card refused because it expired (`{ error, errorCode }`): the
 * 30-day rule's (slock #13254, shared `ACTION_CARD_EXPIRED_ERROR_CODE`), a question card's,
 * and a seat request's (`EXPIRED`, slock `seatRequestService.ts`).
 */
@RaftCoreInternalApi val ActionCardExpiredErrorCodes: Set<String> = setOf("ACTION_CARD_EXPIRED", "QUESTION_EXPIRED", "EXPIRED")

/** Whether a refusal says the card expired ([ActionCardExpiredErrorCodes]). */
@RaftCoreInternalApi fun ScreenError.isActionCardExpiredRefusal(): Boolean =
    serverCode?.trim()?.uppercase()?.let { it in ActionCardExpiredErrorCodes } == true

/**
 * One question of a `question:ask` card as the layout needs it: its kind, how many options it
 * offers (Other not counted) and the width of its widest option label in columns, a CJK or
 * fullwidth character counting 2 (shared `questionAskPlacement`, web `searchSnippetCharWidth`).
 */
@Serializable
@RaftCoreInternalApi data class ThreadActionCardQuestion(
    val kind: String,
    val options: Int = 0,
    val widestOptionColumns: Int = 0,
)

/** [text]'s width in columns as the server's `questionAskPlacement` counts it: East Asian wide / fullwidth characters 2, others 1. */
@RaftCoreInternalApi fun questionLabelColumns(text: String): Int {
    var columns = 0
    var index = 0
    while (index < text.length) {
        val high = text[index]
        val codePoint =
            if (high.isHighSurrogate() && index + 1 < text.length && text[index + 1].isLowSurrogate()) {
                index++
                (high.code - 0xD800 shl 10) + (text[index].code - 0xDC00) + 0x10000
            } else {
                high.code
            }
        columns += build.raft.app.raftSearchSnippetCharWidth(codePoint)
        index++
    }
    return columns
}

/** Wire `action.addressee` of a `question:ask` card: (userId, handle, anyone). */
private fun JsonObject.questionAddressee(): Triple<String?, String?, Boolean> {
    val addressee = this["addressee"] as? JsonObject ?: return Triple(null, null, false)
    return when (addressee.actionCardStringOrNull("kind")) {
        "user" -> Triple(addressee.actionCardStringOrNull("userId"), addressee.actionCardStringOrNull("handle"), false)
        "anyone" -> Triple(null, null, true)
        else -> Triple(null, null, false)
    }
}

/** Wire `action.questions` of a `question:ask` card, cut to what [ThreadActionCardQuestion] keeps. */
private fun JsonObject.questionShapes(): List<ThreadActionCardQuestion> =
    (this["questions"] as? JsonArray).orEmpty().mapNotNull { element ->
        val question = element as? JsonObject ?: return@mapNotNull null
        val kind = question.actionCardStringOrNull("kind") ?: return@mapNotNull null
        val options = (question["options"] as? JsonArray).orEmpty()
        val widest = options.maxOfOrNull { option -> (option as? JsonObject)?.actionCardStringOrNull("label")?.let(::questionLabelColumns) ?: 0 } ?: 0
        ThreadActionCardQuestion(kind, options.size, widest)
    }

/** Wire `installText`: the three fields an app adds to agent prompts. Raw publisher text. */
@Serializable
@RaftCoreInternalApi data class ThreadActionCardInstallText(
    val name: String = "",
    val description: String? = null,
    val whenToUse: String? = null,
)

@Serializable
@RaftCoreInternalApi data class ThreadActionCardMetadataItem(
    val key: String,
    val value: String,
    val redacted: Boolean = false,
)

@Serializable
@RaftCoreInternalApi data class WireActionCardPresentation(
    val title: String? = null,
    val confirmLabel: String? = null,
    val warning: String? = null,
    val genericApprovalAllowed: Boolean = false,
    val displayItems: List<ThreadActionCardMetadataItem> = emptyList(),
    /** `presentation.card` (`action-card.v1`), untrusted until [parseActionCardSpec] reads it. */
    val card: JsonElement? = null,
)

@OptIn(ExperimentalSerializationApi::class)
@KeepGeneratedSerializer
@Serializable(with = WireActionCardMetadataSerializer::class)
@RaftCoreInternalApi data class WireActionCardMetadata(
    val kind: String? = null,
    val version: Int? = null,
    val sourceServerId: String? = null,
    val targetServerName: String? = null,
    val confirmationVersion: Int? = null,
    val forwardedItems: List<WireForwardedBundleItem> = emptyList(),
    /**
     * Keep the canonical action object intact at the wire boundary. Mobile has
     * specialized renderers for a few action types, but a newer server can add
     * fields or action types before the app ships another release. Decoding
     * directly into [WireActionCardAction] would silently discard those fields
     * under `ignoreUnknownKeys`, leaving the fallback card blank.
     */
    val action: JsonObject? = null,
    val state: String = "prepared",
    val executedAt: String? = null,
    val executedByUserName: String? = null,
    val executedByUserId: String? = null,
    val result: WireActionCardResult? = null,
    val presentation: WireActionCardPresentation? = null,
    /** RFC 082 card message (`kind: "message-card"`): the card, untrusted until [parseRaftMessageCard] reads it. */
    val card: JsonElement? = null,
    /** RFC 082: the card's revision, 1 when posted. */
    val revision: Int? = null,
    /** RFC 082: when the card was posted or last replaced (ISO UTC). */
    val updatedAt: String? = null,
    /**
     * RFC 086 (App-sent cards): a card message's acting buttons, Button element id -> RFC 076
     * execute action, kept as JSON and read leniently ([readMessageCardActingButtons]).
     */
    val actions: JsonElement? = null,
    /** RFC 086: the one person (a user id) a card message's acting buttons are for. */
    @kotlinx.serialization.SerialName("for") val forUserId: JsonElement? = null,
    /** The card's deadline (served only, absent without one): [ThreadActionCard.expiresAt]. */
    val expiresAt: String? = null,
    /** A person's request: [ThreadActionCard.requesterUserId]. */
    val requesterUserId: String? = null,
    /** An agent-prepared card: [ThreadActionCard.requesterAgentId]. */
    val requesterAgentId: String? = null,
    /** `question:ask` (served only; slock #16473): whether answerer close is offered by the server, kept leniently as JSON. */
    val answererCanClose: JsonElement? = null,
    /** `question:ask`: when a person closed it without answering (slock #16473). */
    val closedAt: String? = null,
    /** `question:ask`: who closed it without answering (`{ userId, handle }`), kept leniently as JSON. */
    val closedBy: JsonElement? = null,
    /** `question:ask`: the person's message it was withdrawn as handled by (`{ messageId, userId, handle, inCardThread }`), kept leniently as JSON (slock #17265). */
    val handledBy: JsonElement? = null,
    /** `seats:add`: what came of a completed seat request (`SeatRequestOutcome`), kept leniently as JSON. */
    val seatOutcome: JsonElement? = null,
    /*
     * A channel announcement's change line (`kind: "channel-announcement"`, ChannelAnnouncementApi.kt):
     * kept as JSON so a field of a type this client doesn't expect fails only the notice
     * ([readChannelAnnouncementNotice]), never the whole message.
     */
    val change: JsonElement? = null,
    val actor: JsonElement? = null,
    val actorPresent: Boolean = actor != null,
    val artifactId: JsonElement? = null,
    val title: JsonElement? = null,
    /*
     * A task's assignment line (`kind: "task-assignment"`, TaskAssignmentNotice.kt; it also reads
     * [actor]): kept as JSON for the same reason. An explicit `assignee: null` (cleared) and an
     * absent one both decode to null here; either way the line is no hand-off.
     *
     * For [previousAssignee] (botiverse/slock #15631), explicit `null` (nobody held it) must stay
     * apart from absent (older lines written before it was recorded), even under `coerceInputValues
     * = true`. [WireActionCardMetadataSerializer] records key presence in [previousAssigneePresent]
     * from the raw JSON object before field decoding runs.
     */
    val taskNumber: JsonElement? = null,
    val assignee: JsonElement? = null,
    val previousAssignee: JsonElement? = null,
    val previousAssigneePresent: Boolean = previousAssignee != null,
    val reason: JsonElement? = null,
    val answers: JsonElement? = null,
    /*
     * A task-wording line (`kind: "task-amend"`, TaskAmendNotice.kt, botiverse/slock #18333):
     * reuses [taskNumber], [actor], [title]; [changed] and [foldKey] stay lenient JsonElements.
     */
    val changed: JsonElement? = null,
    val foldKey: JsonElement? = null,
    /*
     * A task status line (`kind: "task-status"`, TaskStatusNotice.kt, botiverse/slock #19041):
     * reuses [version], [taskNumber], [actor], [title]; [status] and [backlogReason] stay lenient
     * JsonElements, and [backlogReasonPresent] distinguishes explicit `backlogReason: null`
     * (refused) from absent under `coerceInputValues = true`.
     */
    val status: JsonElement? = null,
    val backlogReason: JsonElement? = null,
    val backlogReasonPresent: Boolean = backlogReason != null,
    /*
     * A task dependency line (`kind: "task-after"`, TaskAfterNotice.kt, botiverse/slock #19962 /
     * #19969): reuses [version], [event], [taskNumber], [title], [actor] ([actorPresent]);
     * [afterTaskNumber], [afterTitle], and [canStart] ([canStartPresent]) stay lenient JsonElements.
     */
    val afterTaskNumber: JsonElement? = null,
    val afterTitle: JsonElement? = null,
    val canStart: JsonElement? = null,
    val canStartPresent: Boolean = canStart != null,
    /*
     * Channel membership & channel rename notices (`kind: "channel-membership"` / `"channel-rename"`,
     * ChannelMembershipNotice.kt / ChannelRenameNotice.kt, botiverse/slock #19388; both reuse
     * [version] and rename reuses [actor]): `channel-membership` carries a string `"action"`
     * whereas action cards carry an object `"action"`, so [WireActionCardMetadataSerializer] routes
     * non-object `"action"` values into [noticeAction] on deserialize and restores `"action"` on
     * serialize without disturbing existing action-card callers.
     */
    val noticeAction: JsonElement? = null,
    val subject: JsonElement? = null,
    val oldName: JsonElement? = null,
    val newName: JsonElement? = null,
    /*
     * A task-created-from-message line (`kind: "task-created-from-message"`,
     * TaskCreatedFromMessageNotice.kt, botiverse/slock #19394): reuses [version] and [actor];
     * [channelNamePresent] distinguishes explicit `channelName: null` (refused) from omitted (DM)
     * under `coerceInputValues = true`.
     */
    val channelName: JsonElement? = null,
    val channelNamePresent: Boolean = channelName != null,
    val tasks: JsonElement? = null,
    /*
     * A Worker ended / undelegated record (`kind: "worker-ended"`, WorkerEndedNotice.kt,
     * botiverse/slock #19399): reuses [version] and [reason]; optional fields (`stoppedBy`,
     * `waitingOn`, `note`, `noteTruncated`, `heldMs`) track key presence so explicit JSON `null`
     * is refused even under `coerceInputValues = true` and round-trips cleanly.
     */
    val event: JsonElement? = null,
    val worker: JsonElement? = null,
    val parent: JsonElement? = null,
    val stoppedBy: JsonElement? = null,
    val stoppedByPresent: Boolean = stoppedBy != null,
    val waitingOn: JsonElement? = null,
    val waitingOnPresent: Boolean = waitingOn != null,
    val failureClass: JsonElement? = null,
    val failureClassPresent: Boolean = failureClass != null,
    val refusalCategory: JsonElement? = null,
    val refusalCategoryPresent: Boolean = refusalCategory != null,
    val durationMs: JsonElement? = null,
    val note: JsonElement? = null,
    val notePresent: Boolean = note != null,
    val noteTruncated: JsonElement? = null,
    val noteTruncatedPresent: Boolean = noteTruncated != null,
    val handedBack: JsonElement? = null,
    val heldMs: JsonElement? = null,
    val heldMsPresent: Boolean = heldMs != null,
    /*
     * A delegated-send receipt's lines (`kind: "delegated-receipt"`, AssistantDmCards.kt): kept as
     * JSON for the same reason.
     */
    val delegatedReceipt: JsonElement? = null,
    val delegatedReceipts: JsonElement? = null,
    val joinedChannels: JsonElement? = null,
    val joinedNotForwarded: JsonElement? = null,
    /*
     * A delivery-hold owner notice's facts (`kind: "delivery-hold-notice"`, DeliveryHoldNotice.kt,
     * botiverse/slock #17582): kept as JSON so malformed/newer fields never break message decoding.
     */
    val notice: JsonElement? = null,
    val computerName: JsonElement? = null,
    val agents: JsonElement? = null,
    val detail: JsonElement? = null,
    val window: JsonElement? = null,
    val model: JsonElement? = null,
    val untilMs: JsonElement? = null,
    val noticeAtMs: JsonElement? = null,
    /*
     * A generic system notice's lines (`kind: "system-notice"`, SystemNotice.kt, botiverse/slock
     * #19029; it also reads [version]): kept as JSON so a line this client can't read fails only
     * the notice ([readSystemNotice]: the row shows its content), never the message.
     */
    val lines: JsonElement? = null,
    /*
     * An inline generated view (`kind: "message-ui"`, MessageUi.kt, botiverse/slock #18954,
     * docs/contracts/message-gen-ui.md; it also reads [version]): kept as JSON so malformed or
     * newer fields degrade only the view ([readMessageUi] -> `unsupported`), never the message row.
     */
    val source: JsonElement? = null,
    val sourceHash: JsonElement? = null,
    val registryVersion: JsonElement? = null,
    val snapshot: JsonElement? = null,
    /*
     * A Codex Realtime DM voice call record (`kind: "voice-call-record"`, VoiceCallRecord.kt,
     * `#wg-live:#80` / `#wg-live:#81`; reuses [version]): kept as lenient JsonElements so
     * malformed or newer fields degrade only the card (rendering `message.content` as ordinary
     * text), never dropping the DM message row.
     */
    val callId: JsonElement? = null,
    val startedAt: JsonElement? = null,
    val endedAt: JsonElement? = null,
    val durationSec: JsonElement? = null,
    val endReason: JsonElement? = null,
    val interrupted: JsonElement? = null,
    val hasTranscript: JsonElement? = null,
    val transcriptLocation: JsonElement? = null,
    val turnCount: JsonElement? = null,
    val callerLabel: JsonElement? = null,
    val agentLabel: JsonElement? = null,
    val truncated: JsonElement? = null,
)

/** The generic system notice this `actionMetadata` carries, read as the shared reader reads it; null for anything else. */
@RaftCoreInternalApi fun WireActionCardMetadata.systemNotice(): SystemNotice? {
    if (kind != SYSTEM_NOTICE_KIND) return null
    return readSystemNotice(
        JsonObject(
            buildMap {
                put("kind", JsonPrimitive(SYSTEM_NOTICE_KIND))
                version?.let { put("version", JsonPrimitive(it)) }
                lines?.let { put("lines", it) }
                subject?.let { put("subject", it) }
            }
        )
    )
}

/** The standalone `subject` of a generic system notice (valid even when `lines` fail to parse). */
@RaftCoreInternalApi fun WireActionCardMetadata.systemNoticeSubject(): SystemNoticeSubject? {
    if (kind != SYSTEM_NOTICE_KIND || subject == null) return null
    return readSystemNoticeSubject(
        JsonObject(
            mapOf(
                "kind" to JsonPrimitive(SYSTEM_NOTICE_KIND),
                "subject" to subject,
            )
        )
    )
}

/** The delegated-send receipt's metadata string this `actionMetadata` projects to; empty for anything else. */
@RaftCoreInternalApi fun WireActionCardMetadata.delegatedReceiptMetadata(): Map<String, String> {
    if (kind != DELEGATED_RECEIPT_KIND) return emptyMap()
    return delegatedReceiptMessageMetadata(
        JsonObject(
            buildMap {
                put("kind", JsonPrimitive(DELEGATED_RECEIPT_KIND))
                delegatedReceipt?.let { put("delegatedReceipt", it) }
                delegatedReceipts?.let { put("delegatedReceipts", it) }
                joinedChannels?.let { put("joinedChannels", it) }
                joinedNotForwarded?.let { put("joinedNotForwarded", it) }
            }
        )
    )
}

/** The channel announcement notice this `actionMetadata` carries, read as the web reads it; null for anything else. */
@RaftCoreInternalApi fun WireActionCardMetadata.channelAnnouncementNotice(): ChannelAnnouncementNotice? {
    if (kind != CHANNEL_ANNOUNCEMENT_NOTICE_KIND) return null
    return readChannelAnnouncementNotice(
        JsonObject(
            buildMap {
                put("kind", JsonPrimitive(CHANNEL_ANNOUNCEMENT_NOTICE_KIND))
                change?.let { put("change", it) }
                actor?.let { put("actor", it) }
                artifactId?.let { put("artifactId", it) }
                title?.let { put("title", it) }
            }
        )
    )
}

/** The task assignment notice this `actionMetadata` carries, read as the web reads it; null for anything else. */
@RaftCoreInternalApi fun WireActionCardMetadata.taskAssignmentNotice(): TaskAssignmentNotice? {
    if (kind != TASK_ASSIGNMENT_NOTICE_KIND) return null
    return readTaskAssignmentNotice(
        JsonObject(
            buildMap {
                put("kind", JsonPrimitive(TASK_ASSIGNMENT_NOTICE_KIND))
                taskNumber?.let { put("taskNumber", it) }
                title?.let { put("title", it) }
                actor?.let { put("actor", it) }
                put("assignee", assignee ?: JsonNull)
                if (previousAssigneePresent) put("previousAssignee", previousAssignee ?: JsonNull)
                reason?.let { put("reason", it) }
                answers?.let { put("answers", it) }
            }
        )
    )
}

/** The task-wording notice this `actionMetadata` carries, read as the web reads it; null for anything else. */
@RaftCoreInternalApi fun WireActionCardMetadata.taskAmendNotice(): TaskAmendNotice? {
    if (kind != TASK_AMEND_NOTICE_KIND) return null
    return readTaskAmendNotice(
        JsonObject(
            buildMap {
                put("kind", JsonPrimitive(TASK_AMEND_NOTICE_KIND))
                taskNumber?.let { put("taskNumber", it) }
                actor?.let { put("actor", it) }
                changed?.let { put("changed", it) }
                title?.let { put("title", it) }
                foldKey?.let { put("foldKey", it) }
            }
        )
    )
}

/** The channel membership notice this `actionMetadata` carries, read as the shared reader reads it; null for anything else. */
@RaftCoreInternalApi fun WireActionCardMetadata.channelMembershipNotice(): ChannelMembershipNotice? {
    if (kind != CHANNEL_MEMBERSHIP_NOTICE_KIND) return null
    return readChannelMembershipNotice(
        JsonObject(
            buildMap {
                put("kind", JsonPrimitive(CHANNEL_MEMBERSHIP_NOTICE_KIND))
                version?.let { put("version", JsonPrimitive(it)) }
                (noticeAction ?: action)?.let { put("action", it) }
                subject?.let { put("subject", it) }
            }
        )
    )
}

/** The channel rename notice this `actionMetadata` carries, read as the shared reader reads it; null for anything else. */
@RaftCoreInternalApi fun WireActionCardMetadata.channelRenameNotice(): ChannelRenameNotice? {
    if (kind != CHANNEL_RENAME_NOTICE_KIND) return null
    return readChannelRenameNotice(
        JsonObject(
            buildMap {
                put("kind", JsonPrimitive(CHANNEL_RENAME_NOTICE_KIND))
                version?.let { put("version", JsonPrimitive(it)) }
                actor?.let { put("actor", it) }
                oldName?.let { put("oldName", it) }
                newName?.let { put("newName", it) }
            }
        )
    )
}

/** The task-created-from-message notice this `actionMetadata` carries, read as the shared reader reads it; null for anything else. */
@RaftCoreInternalApi fun WireActionCardMetadata.taskCreatedFromMessageNotice(): TaskCreatedFromMessageNotice? {
    if (kind != TASK_CREATED_FROM_MESSAGE_NOTICE_KIND) return null
    return readTaskCreatedFromMessageNotice(
        JsonObject(
            buildMap {
                put("kind", JsonPrimitive(TASK_CREATED_FROM_MESSAGE_NOTICE_KIND))
                version?.let { put("version", JsonPrimitive(it)) }
                actor?.let { put("actor", it) }
                if (channelNamePresent) put("channelName", channelName ?: JsonNull)
                tasks?.let { put("tasks", it) }
            }
        )
    )
}

/** The Worker ended / undelegated notice this `actionMetadata` carries, read as the shared reader reads it; null for anything else. */
@RaftCoreInternalApi fun WireActionCardMetadata.workerEndedNotice(): WorkerEndedNotice? {
    if (kind != WORKER_ENDED_NOTICE_KIND) return null
    return readWorkerEndedNotice(
        JsonObject(
            buildMap {
                put("kind", JsonPrimitive(WORKER_ENDED_NOTICE_KIND))
                version?.let { put("version", JsonPrimitive(it)) }
                event?.let { put("event", it) }
                worker?.let { put("worker", it) }
                parent?.let { put("parent", it) }
                reason?.let { put("reason", it) }
                if (stoppedByPresent) put("stoppedBy", stoppedBy ?: JsonNull)
                if (waitingOnPresent) put("waitingOn", waitingOn ?: JsonNull)
                if (failureClassPresent) put("failureClass", failureClass ?: JsonNull)
                if (refusalCategoryPresent) put("refusalCategory", refusalCategory ?: JsonNull)
                durationMs?.let { put("durationMs", it) }
                if (notePresent) put("note", note ?: JsonNull)
                if (noteTruncatedPresent) put("noteTruncated", noteTruncated ?: JsonNull)
                handedBack?.let { put("handedBack", it) }
                if (heldMsPresent) put("heldMs", heldMs ?: JsonNull)
            }
        )
    )
}

/** The task status notice this `actionMetadata` carries, read as the shared reader reads it; null for anything else. */
@RaftCoreInternalApi fun WireActionCardMetadata.taskStatusNotice(): TaskStatusNotice? {
    if (kind != TASK_STATUS_NOTICE_KIND) return null
    return readTaskStatusNotice(
        JsonObject(
            buildMap {
                put("kind", JsonPrimitive(TASK_STATUS_NOTICE_KIND))
                version?.let { put("version", JsonPrimitive(it)) }
                taskNumber?.let { put("taskNumber", it) }
                actor?.let { put("actor", it) }
                status?.let { put("status", it) }
                title?.let { put("title", it) }
                if (backlogReasonPresent) put("backlogReason", backlogReason ?: JsonNull)
            }
        )
    )
}

/** The task dependency notice this `actionMetadata` carries, read as the shared reader reads it; null for anything else. */
@RaftCoreInternalApi fun WireActionCardMetadata.taskAfterNotice(): TaskAfterNotice? {
    if (kind != TASK_AFTER_NOTICE_KIND) return null
    return readTaskAfterNotice(
        JsonObject(
            buildMap {
                put("kind", JsonPrimitive(TASK_AFTER_NOTICE_KIND))
                version?.let { put("version", JsonPrimitive(it)) }
                event?.let { put("event", it) }
                taskNumber?.let { put("taskNumber", it) }
                title?.let { put("title", it) }
                afterTaskNumber?.let { put("afterTaskNumber", it) }
                afterTitle?.let { put("afterTitle", it) }
                if (actorPresent) put("actor", actor ?: JsonNull)
                if (canStartPresent) put("canStart", canStart ?: JsonNull)
            }
        )
    )
}

/** The delivery-hold owner notice this `actionMetadata` carries, read as the web reads it; null for anything else. */
@RaftCoreInternalApi fun WireActionCardMetadata.deliveryHoldNotice(): DeliveryHoldNotice? {
    if (kind != DELIVERY_HOLD_NOTICE_KIND) return null
    return readDeliveryHoldNotice(
        JsonObject(
            buildMap {
                put("kind", JsonPrimitive(DELIVERY_HOLD_NOTICE_KIND))
                version?.let { put("version", JsonPrimitive(it)) }
                notice?.let { put("notice", it) }
                computerName?.let { put("computerName", it) }
                agents?.let { put("agents", it) }
                reason?.let { put("reason", it) }
                detail?.let { put("detail", it) }
                window?.let { put("window", it) }
                model?.let { put("model", it) }
                untilMs?.let { put("untilMs", it) }
                noticeAtMs?.let { put("noticeAtMs", it) }
            }
        )
    )
}

@OptIn(ExperimentalSerializationApi::class)
@RaftCoreInternalApi object WireActionCardMetadataSerializer :
    JsonTransformingSerializer<WireActionCardMetadata>(WireActionCardMetadata.generatedSerializer()) {
    override fun transformDeserialize(element: JsonElement): JsonElement {
        if (element !is JsonObject) return JsonObject(emptyMap())
        val sanitized =
            buildMap<String, JsonElement> {
                for ((key, value) in element) {
                    when (key) {
                        "kind", "sourceServerId", "targetServerName", "executedAt", "executedByUserName",
                        "executedByUserId", "updatedAt", "expiresAt", "requesterUserId", "requesterAgentId", "closedAt",
                        -> if (value is JsonPrimitive && value.isString) put(key, value)
                        "state" -> if (value is JsonPrimitive && value.isString) put(key, value)
                        "version", "confirmationVersion", "revision" -> value.wireSafeIntOrNull()?.let { put(key, JsonPrimitive(it)) }
                        "action" ->
                            if (value is JsonObject) {
                                put(key, value)
                            } else {
                                put("noticeAction", value)
                            }
                        "forwardedItems" ->
                            if (value is JsonArray &&
                                runCatching {
                                    threadActionCardJson.decodeFromJsonElement(ListSerializer(WireForwardedBundleItem.serializer()), value)
                                }.isSuccess
                            ) {
                                put(key, value)
                            }
                        "result" -> (value as? JsonObject)?.let { put(key, sanitizeWireActionCardResult(it)) }
                        "presentation" -> (value as? JsonObject)?.let { put(key, sanitizeWireActionCardPresentation(it)) }
                        "card", "actions", "for", "answererCanClose", "closedBy", "handledBy", "seatOutcome",
                        "change", "actor", "artifactId", "title", "taskNumber", "assignee", "previousAssignee",
                        "reason", "answers", "changed", "foldKey", "status", "backlogReason",
                        "afterTaskNumber", "afterTitle", "canStart",
                        "subject", "oldName", "newName", "channelName", "tasks",
                        "event", "worker", "parent", "stoppedBy", "waitingOn", "failureClass", "refusalCategory",
                        "durationMs", "note", "noteTruncated", "handedBack", "heldMs",
                        "delegatedReceipt", "delegatedReceipts", "joinedChannels", "joinedNotForwarded",
                        "notice", "computerName", "agents", "detail", "window", "model", "untilMs", "noticeAtMs", "lines",
                        "source", "sourceHash", "registryVersion", "snapshot",
                        "callId", "startedAt", "endedAt", "durationSec", "endReason", "interrupted",
                        "hasTranscript", "transcriptLocation", "turnCount", "callerLabel", "agentLabel", "truncated",
                        -> put(key, value)
                        // Unknown future keys are dropped here so strict Json decoders never drop the message row.
                    }
                }
                for ((field, flag) in PresenceTrackedFields) {
                    put(flag, JsonPrimitive(field in element))
                }
            }
        return JsonObject(sanitized)
    }

    override fun transformSerialize(element: JsonElement): JsonElement {
        if (element !is JsonObject) return element
        val hasInternalFlags = PresenceTrackedFields.any { (_, flag) -> flag in element }
        val hasNoticeAction = "noticeAction" in element
        if (!hasInternalFlags && !hasNoticeAction) return element
        val presenceByField =
            PresenceTrackedFields.associate { (field, flag) ->
                field to (element[flag] as? JsonPrimitive)?.booleanOrNull
            }
        val noticeActionValue = element["noticeAction"]?.takeUnless { it is JsonNull }
        val actionMissingOrNull = element["action"] == null || element["action"] is JsonNull
        return JsonObject(
            buildMap {
                for ((key, value) in element) {
                    if (key in PresenceTrackedFlagKeys || key == "noticeAction") continue
                    if (key == "action" && actionMissingOrNull && noticeActionValue != null) continue
                    // Under encodeDefaults = true, an omitted nullable field serializes as JsonNull
                    // alongside `*Present = false`; drop the synthesized null so re-decoding keeps it omitted.
                    if (presenceByField[key] == false && value is JsonNull) continue
                    put(key, value)
                }
                // Under encodeDefaults = false, an explicit JSON null decodes to Kotlin null (default)
                // with `*Present = true`; restore JsonNull so re-decoding preserves explicit presence.
                for ((field, present) in presenceByField) {
                    if (present == true && field !in this) {
                        put(field, JsonNull)
                    }
                }
                if (actionMissingOrNull && noticeActionValue != null) {
                    put("action", noticeActionValue)
                }
            }
        )
    }

    private val PresenceTrackedFields =
        listOf(
            "actor" to "actorPresent",
            "previousAssignee" to "previousAssigneePresent",
            "backlogReason" to "backlogReasonPresent",
            "canStart" to "canStartPresent",
            "channelName" to "channelNamePresent",
            "stoppedBy" to "stoppedByPresent",
            "waitingOn" to "waitingOnPresent",
            "failureClass" to "failureClassPresent",
            "refusalCategory" to "refusalCategoryPresent",
            "note" to "notePresent",
            "noteTruncated" to "noteTruncatedPresent",
            "heldMs" to "heldMsPresent",
        )
    private val PresenceTrackedFlagKeys = PresenceTrackedFields.mapTo(HashSet()) { it.second }
}

private fun JsonElement?.wireSafeIntOrNull(): Int? =
    (this as? JsonPrimitive)
        ?.takeIf { !it.isString }
        ?.content
        ?.toDoubleOrNull()
        ?.takeIf { it.isFinite() && it % 1.0 == 0.0 && it >= Int.MIN_VALUE && it <= Int.MAX_VALUE }
        ?.toInt()

private fun JsonElement?.wireStringListOrNull(): JsonArray? {
    val arr = this as? JsonArray ?: return null
    val strings = arr.filter { it is JsonPrimitive && it.isString }
    return JsonArray(strings)
}

/**
 * Sanitizes wire `actionMetadata.result` per-field so a future card result kind reusing a common
 * field name with a different JSON shape (e.g. `addresses: ["a@b.com"]` or `id: 42`) drops only
 * that incompatible field instead of failing message deserialization.
 */
private fun sanitizeWireActionCardResult(obj: JsonObject): JsonObject =
    JsonObject(
        buildMap {
            for ((key, value) in obj) {
                when (key) {
                    "kind", "id", "name", "channelId", "channelName", "clientId", "clientKey", "clientName",
                    "ownerAgentId", "ownerAgentName", "agentId", "mcpServerId", "targetMachineId",
                    "ticketId", "source", "setupUrl", "batchId", "state", "outcome", "note",
                    "runBy", "login", "loginClaimExpiresAt",
                    -> if (value is JsonPrimitive && value.isString) put(key, value)
                    "addedHumanIds", "addedAgentIds", "channelIds" -> value.wireStringListOrNull()?.let { put(key, it) }
                    "addresses" -> value.wireSafeIntOrNull()?.let { put(key, JsonPrimitive(it)) }
                }
            }
        }
    )

/**
 * Sanitizes wire `actionMetadata.presentation` per-field so an unexpected legacy field never
 * discards `presentation.card` (`action-card.v1`) or breaks message deserialization.
 */
private fun sanitizeWireActionCardPresentation(obj: JsonObject): JsonObject =
    JsonObject(
        buildMap {
            for ((key, value) in obj) {
                when (key) {
                    "title", "confirmLabel", "warning" -> if (value is JsonPrimitive && value.isString) put(key, value)
                    "genericApprovalAllowed" ->
                        if (value is JsonPrimitive && !value.isString && value.booleanOrNull != null) put(key, value)
                    "displayItems" ->
                        (value as? JsonArray)?.let { items ->
                            val validItems =
                                items.mapNotNull { entry ->
                                    val item = entry as? JsonObject ?: return@mapNotNull null
                                    val itemKey = (item["key"] as? JsonPrimitive)?.takeIf { it.isString } ?: return@mapNotNull null
                                    val itemValue = (item["value"] as? JsonPrimitive)?.takeIf { it.isString } ?: return@mapNotNull null
                                    val redacted = (item["redacted"] as? JsonPrimitive)?.takeIf { !it.isString }?.booleanOrNull ?: false
                                    JsonObject(mapOf("key" to itemKey, "value" to itemValue, "redacted" to JsonPrimitive(redacted)))
                                }
                            put(key, JsonArray(validItems))
                        }
                    "card" -> put(key, value)
                }
            }
        }
    )

@Serializable
@RaftCoreInternalApi data class WireActionCardAction(
    val type: String = "",
    val name: String? = null,
    val description: String? = null,
    val visibility: String? = null,
    val channel: String? = null,
    val suggestedComputer: String? = null,
    val requiredComputer: String? = null,
    val hosting: String? = null,
    val model: String? = null,
    val humans: List<String> = emptyList(),
    val agents: List<String> = emptyList(),
    val initialHumans: List<String> = emptyList(),
    val initialAgents: List<String> = emptyList(),
    val draftHint: String? = null,
    val requestId: String? = null,
    val batchId: String? = null,
    val agentId: String? = null,
    val agentName: String? = null,
    /** `integration:connect_mcp`: the MCP App id (`action.mcpServerId` or `result.mcpServerId`). */
    val mcpServerId: String? = null,
    val clientId: String? = null,
    val clientKey: String? = null,
    val clientName: String? = null,
    /**
     * `integration:install_marketplace_app`: SHA-256 hex of the raw publisher-controlled app name
     * at prepare time (wire `action.clientNameSha256`, slock #13217). Compared against the live
     * Marketplace record's raw name before allowing Install.
     */
    val clientNameSha256: String? = null,
    val scopes: List<String> = emptyList(),
    val installScopes: List<String>? = null,
    val installGroups: List<String>? = null,
    val installTextRevisionId: String? = null,
    val installText: ThreadActionCardInstallText? = null,
    val targetAgent: String? = null,
)

@Serializable
@RaftCoreInternalApi data class WireActionCardResult(
    val kind: String = "",
    val id: String? = null,
    val name: String? = null,
    val channelId: String? = null,
    val channelName: String? = null,
    val clientId: String? = null,
    val clientKey: String? = null,
    val clientName: String? = null,
    val ownerAgentId: String? = null,
    val ownerAgentName: String? = null,
    val agentId: String? = null,
    val mcpServerId: String? = null,
    val targetMachineId: String? = null,
    val addedHumanIds: List<String> = emptyList(),
    val addedAgentIds: List<String> = emptyList(),
    /** `product-feedback`: the Hands ticket (null when Hands named none). */
    val ticketId: String? = null,
    /** `product-feedback` (S0.3): the Hands app the ticket was filed into (`web`, `ios`, `android`, `ohos`); absent on older cards. */
    val source: String? = null,
    /** `external-invites` (slock #16530): number of addresses recorded on the card (0 for connect-only). */
    val addresses: Int? = null,
    /** `marketplace-app-installation`: optional post-install setup URL shown as "Continue setup". */
    val setupUrl: String? = null,
    /** `agent-migration-batch`: batch id and state (`running`, `completed`, `stopped_on_failure`, `cancelled`). */
    val batchId: String? = null,
    val state: String? = null,
    /** `prepared-request` (RFC 085 §4.4): `"approved"`, `"declined"`, `"success"`, `"unknown"`, or `"changed_since_prepared"`. */
    val outcome: String? = null,
    /** `prepared-request` (slock #20373): optional note (`"agent_archived"`, `"agent_name_taken"`, `"not_running"`). */
    val note: String? = null,
    /** `external-agent` (botiverse/slock #18640): who runs it, the channels it joined, where its login stands and until when. */
    val runBy: String? = null,
    val channelIds: List<String> = emptyList(),
    val login: String? = null,
    val loginClaimExpiresAt: String? = null,
)

@RaftCoreInternalApi fun WireActionCardMetadata?.toThreadActionCard(): ThreadActionCard? {
    val meta = this ?: return null
    if (meta.kind != "action-card") return null
    val actionObject = meta.action ?: return null
    // Read every legacy action field leniently per-field so a future action type reusing common
    // keys with different JSON shapes (e.g. `channel: { id, name }`, `agents: [{ id }]`) never
    // collapses a valid `action-card.v1` card down to plain-text fallback.
    val type = actionObject.actionCardStringOrNull("type") ?: return null
    val addressee = actionObject.questionAddressee()
    val isMcpAccountRequest = type.equals(ConnectMcpActionCardType, ignoreCase = true) && addressee.first != null
    return ThreadActionCard(
        type = type,
        state = meta.state.ifBlank { "prepared" },
        name = actionObject.actionCardRawStringOrNull("name").orEmpty(),
        description = actionObject.actionCardStringOrNull("description"),
        visibility = actionObject.actionCardStringOrNull("visibility"),
        channel = actionObject.actionCardStringOrNull("channel"),
        suggestedComputer = actionObject.actionCardStringOrNull("suggestedComputer"),
        requiredComputer = actionObject.actionCardStringOrNull("requiredComputer"),
        suggestedRuntime = actionObject.actionCardStringOrNull("suggestedRuntime")?.trim(),
        suggestedModel = createAgentSuggestedModelOrNull(actionObject.actionCardStringOrNull("suggestedModel")),
        suggestedEffort = createAgentSuggestedEffortOrNull(actionObject.actionCardStringOrNull("suggestedEffort")),
        suggestedEnvVars = actionObject.actionCardStringMap("suggestedEnvVars"),
        hosting =
            actionObject.actionCardStringOrNull("hosting")
                ?.trim()
                ?.lowercase()
                ?.takeIf { it == "computer" || it == "antiproton" },
        model = actionObject.actionCardStringOrNull("model")?.trim()?.takeIf { it.isNotEmpty() },
        humans = actionObject.actionCardStringList("humans"),
        agents = actionObject.actionCardStringList("agents"),
        initialHumans = actionObject.actionCardStringList("initialHumans"),
        initialAgents = actionObject.actionCardStringList("initialAgents"),
        draftHint = actionObject.actionCardStringOrNull("draftHint"),
        executedAt = meta.executedAt?.takeIf { it.isNotBlank() },
        executedByUserName = meta.executedByUserName?.takeIf { it.isNotBlank() },
        executedByUserId = meta.executedByUserId?.takeIf { it.isNotBlank() },
        resultKind = meta.result?.kind?.takeIf { it.isNotBlank() },
        resultOutcome = meta.result?.outcome?.takeIf { it.isNotBlank() },
        resultNote = meta.result?.note?.takeIf { it.isNotBlank() },
        resultTicketId = meta.result?.ticketId?.takeIf { it.isNotBlank() },
        resultSource = meta.result?.source?.takeIf { it.isNotBlank() },
        resultId = firstNonBlank(meta.result?.id, meta.result?.channelId, meta.result?.clientId, meta.result?.ownerAgentId, meta.result?.agentId),
        resultTargetMachineId = meta.result?.targetMachineId?.takeIf { it.isNotBlank() },
        batchId = firstNonBlank(actionObject.actionCardStringOrNull("batchId"), meta.result?.batchId),
        resultBatchState =
            meta.result?.state
                ?.takeIf { meta.result.kind == "agent-migration-batch" && it.isNotBlank() },
        resultName = firstNonBlank(meta.result?.name, meta.result?.clientName, meta.result?.ownerAgentName),
        resultChannelName = meta.result?.channelName?.takeIf { it.isNotBlank() },
        resultAddedHumanIds = meta.result?.addedHumanIds.orEmpty(),
        resultAddedAgentIds = meta.result?.addedAgentIds.orEmpty(),
        requestId = actionObject.actionCardStringOrNull("requestId"),
        agentId = actionObject.actionCardStringOrNull("agentId"),
        agentName = actionObject.actionCardStringOrNull("agentName"),
        mcpServerId = firstNonBlank(actionObject.actionCardStringOrNull("mcpServerId"), meta.result?.mcpServerId),
        clientId = actionObject.actionCardStringOrNull("clientId"),
        clientKey = actionObject.actionCardStringOrNull("clientKey"),
        clientName = actionObject.actionCardStringOrNull("clientName"),
        clientNameSha256 = actionObject.actionCardStringOrNull("clientNameSha256")?.trim()?.lowercase()?.takeIf { it.isNotEmpty() },
        scopes = actionObject.actionCardStringList("scopes"),
        installScopes = actionObject.actionCardNullableStringList("installScopes"),
        installGroups = actionObject.actionCardNullableStringList("installGroups"),
        installTextRevisionId = actionObject.actionCardStringOrNull("installTextRevisionId"),
        installText = actionObject.actionCardInstallTextOrNull("installText"),
        targetAgent = actionObject.actionCardStringOrNull("targetAgent"),
        metadataItems = meta.presentation?.displayItems?.toSafeServerPresentationItems()?.takeIf { it.isNotEmpty() }
            ?: actionObject.toSafeActionCardMetadataItems(),
        presentationTitle = meta.presentation?.title?.takeIf { it.isNotBlank() },
        presentationConfirmLabel = meta.presentation?.confirmLabel?.takeIf { it.isNotBlank() },
        presentationWarning = meta.presentation?.warning?.takeIf { it.isNotBlank() },
        genericApprovalAllowed = meta.presentation?.genericApprovalAllowed == true,
        sourceServerId = meta.sourceServerId?.takeIf { it.isNotBlank() },
        targetServerName = meta.targetServerName?.takeIf { it.isNotBlank() },
        confirmationVersion = meta.confirmationVersion,
        presentationCardJson = meta.presentation?.card?.takeIf { parseActionCardSpec(it) != null }?.toString(),
        // Top level beside `state`; else the action's own deadline (a question card from an older
        // server, a card stored expired that keeps it there: web useExpiredCardLine). An addressed
        // MCP account-request card keeps its 24h deadline in `action.expiresAt` even when the
        // envelope carries a 30-day deadline or after execution (controls the 24h stop-asking window).
        expiresAt =
            if (isMcpAccountRequest) {
                actionObject.actionCardStringOrNull("expiresAt") ?: meta.expiresAt?.takeIf { it.isNotBlank() }
            } else {
                meta.expiresAt?.takeIf { it.isNotBlank() } ?: actionObject.actionCardStringOrNull("expiresAt")
            },
        requesterUserId = meta.requesterUserId?.takeIf { it.isNotBlank() },
        requesterAgentId = meta.requesterAgentId?.takeIf { it.isNotBlank() },
        questionAddresseeUserId = addressee.first,
        questionAddresseeHandle = addressee.second,
        questionAsksAnyone = addressee.third,
        questions = actionObject.questionShapes(),
        questionHasPages = actionObject["pages"].let { it != null && it !is JsonNull },
        questionExpiresInMinutes = (actionObject["expiresInMinutes"] as? JsonPrimitive)?.takeIf { !it.isString }?.content?.toDoubleOrNull()?.toInt()?.takeIf { it > 0 },
        answererCanClose = (meta.answererCanClose as? JsonPrimitive)?.takeIf { !it.isString }?.booleanOrNull == true,
        closedAt = meta.closedAt?.takeIf { it.isNotBlank() },
        closedBy =
            (meta.closedBy as? JsonObject)?.let { closer ->
                ThreadActionCardClosedBy(
                    userId = closer.actionCardStringOrNull("userId"),
                    handle = closer.actionCardStringOrNull("handle"),
                )
            },
        handledBy = meta.handledBy.parseActionCardHandledBy(),
        seatsAddCount = (actionObject["seats"] as? JsonPrimitive)?.takeIf { !it.isString }?.content?.toDoubleOrNull()?.toInt()?.takeIf { it > 0 },
        seatsAddPurpose = parseSeatsAddPurpose(actionObject["purpose"] as? JsonObject),
        externalInviteAddresses =
            (actionObject["addresses"] as? JsonPrimitive)
                ?.takeIf { !it.isString }
                ?.content
                ?.toDoubleOrNull()
                ?.takeIf { it >= 0.0 && it % 1.0 == 0.0 && it <= Int.MAX_VALUE }
                ?.toInt(),
        resultAddresses = meta.result?.addresses?.takeIf { it >= 0 },
        resultSetupUrl = meta.result?.setupUrl?.trim()?.takeIf { it.isNotBlank() },
        seatOutcome = meta.seatOutcome.parseActionCardSeatOutcome(),
        externalAgentRunBy = actionObject.actionCardStringOrNull("runBy")?.trim()?.takeIf { type.equals(AgentCreateExternalActionCardType, ignoreCase = true) },
        externalAgentChannels =
            if (type.equals(AgentCreateExternalActionCardType, ignoreCase = true)) actionObject.actionCardStringList("channels") else emptyList(),
        resultRunBy = meta.result?.runBy?.trim()?.takeIf { meta.result.kind == "external-agent" && it.isNotEmpty() },
        resultChannelIds = meta.result?.takeIf { it.kind == "external-agent" }?.channelIds.orEmpty(),
        resultLogin = meta.result?.login?.trim()?.takeIf { meta.result.kind == "external-agent" && it.isNotEmpty() },
        resultLoginClaimExpiresAt =
            meta.result?.loginClaimExpiresAt?.trim()?.takeIf { meta.result.kind == "external-agent" && it.isNotEmpty() },
    )
}

/**
 * Parses wire `seatOutcome` (slock `SeatRequestOutcome`) leniently: unknown kinds, purposes, roles,
 * or malformed numeric counts return `null` so a newer server never drops the card.
 */
private fun JsonElement?.parseActionCardSeatOutcome(): ThreadActionCardSeatOutcome? {
    val obj = this as? JsonObject ?: return null
    fun JsonObject.nonNegativeIntOrNull(key: String): Int? =
        (this[key] as? JsonPrimitive)
            ?.takeIf { !it.isString }
            ?.content
            ?.toDoubleOrNull()
            ?.takeIf { it >= 0.0 && it % 1.0 == 0.0 && it <= Int.MAX_VALUE }
            ?.toInt()
    fun JsonObject.seatRoleOrNull(): String? =
        actionCardStringOrNull("role")?.trim()?.takeIf { it == "member" || it == "admin" }
    return when (obj.actionCardStringOrNull("kind")) {
        "invites" -> {
            val sent = obj.nonNegativeIntOrNull("sent") ?: return null
            val failed = obj.nonNegativeIntOrNull("failed") ?: return null
            ThreadActionCardSeatOutcome.Invites(sent = sent, failed = failed)
        }
        "promoted" -> {
            val name = obj.actionCardStringOrNull("name")?.trim() ?: return null
            val role = obj.seatRoleOrNull() ?: return null
            ThreadActionCardSeatOutcome.Promoted(name = name, role = role)
        }
        "ready" ->
            when (obj.actionCardStringOrNull("purpose")) {
                "agent:create" -> {
                    val name = obj.actionCardStringOrNull("name")?.trim() ?: return null
                    ThreadActionCardSeatOutcome.ReadyAgentCreate(name = name)
                }
                "assistant:create" -> ThreadActionCardSeatOutcome.ReadyAssistantCreate
                "invite" -> {
                    val count = obj.nonNegativeIntOrNull("count")?.takeIf { it >= 1 } ?: return null
                    ThreadActionCardSeatOutcome.ReadyInvite(count = count)
                }
                "member:promote" -> {
                    val name = obj.actionCardStringOrNull("name")?.trim() ?: return null
                    val role = obj.seatRoleOrNull() ?: return null
                    ThreadActionCardSeatOutcome.ReadyMemberPromote(name = name, role = role)
                }
                "join" -> ThreadActionCardSeatOutcome.ReadyJoin
                else -> null
            }
        "requester_cannot" -> ThreadActionCardSeatOutcome.RequesterCannot
        "not_needed" -> ThreadActionCardSeatOutcome.NotNeeded
        else -> null
    }
}

/**
 * Parses wire `handledBy` (`{ messageId, userId, handle, inCardThread }`, slock #17265) leniently:
 * requires non-blank string `messageId`, `userId`, and `handle`; `inCardThread` defaults to false
 * when absent or null, and any non-boolean value rejects the object cleanly.
 */
private fun JsonElement?.parseActionCardHandledBy(): ThreadActionCardHandledBy? {
    val obj = this as? JsonObject ?: return null
    val messageId = obj.actionCardStringOrNull("messageId")?.trim() ?: return null
    val userId = obj.actionCardStringOrNull("userId")?.trim() ?: return null
    val handle = obj.actionCardStringOrNull("handle")?.trim() ?: return null
    val inCardThread =
        when (val raw = obj["inCardThread"]) {
            null, JsonNull -> false
            is JsonPrimitive -> if (raw.isString) return null else raw.booleanOrNull ?: return null
            else -> return null
        }
    return ThreadActionCardHandledBy(
        messageId = messageId,
        userId = userId,
        handle = handle,
        inCardThread = inCardThread,
    )
}

private fun JsonObject.actionCardStringOrNull(key: String): String? =
    (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content?.takeIf { it.isNotBlank() }

private fun JsonObject.actionCardRawStringOrNull(key: String): String? =
    (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content

private fun JsonObject.actionCardStringList(key: String): List<String> {
    val array = this[key] as? JsonArray ?: return emptyList()
    return array.mapNotNull { element -> (element as? JsonPrimitive)?.takeIf { it.isString }?.content }
}

/** Keeps an explicit empty array (`[]`) apart from absent / null / non-array (`null`). */
private fun JsonObject.actionCardNullableStringList(key: String): List<String>? {
    val array = this[key] as? JsonArray ?: return null
    val strings = ArrayList<String>(array.size)
    for (element in array) {
        val primitive = element as? JsonPrimitive ?: return null
        if (!primitive.isString) return null
        strings.add(primitive.content)
    }
    return strings
}

private fun JsonObject.actionCardInstallTextOrNull(key: String): ThreadActionCardInstallText? {
    val obj = this[key] as? JsonObject ?: return null
    return ThreadActionCardInstallText(
        name = obj.actionCardRawStringOrNull("name").orEmpty(),
        description = obj.actionCardRawStringOrNull("description"),
        whenToUse = obj.actionCardRawStringOrNull("whenToUse"),
    )
}

/** Reads a JSON string->string map leniently, preserving entry order and empty string values (slock #16341). */
private fun JsonObject.actionCardStringMap(key: String): Map<String, String> {
    val obj = this[key] as? JsonObject ?: return emptyMap()
    return buildMap {
        for ((entryKey, element) in obj) {
            val primitive = element as? JsonPrimitive ?: continue
            if (primitive.isString) put(entryKey, primitive.content)
        }
    }
}

private const val ACTION_CARD_SPEC_CACHE_SIZE = 64

/**
 * Parsed cards by their JSON: the thread rebuilds a [ThreadActionCard] from message metadata on
 * every read (`RaftThreadMessageItem.threadActionCard()`), so the card is parsed once per JSON, not
 * per recomposition. Copy-on-write and bounded (oldest out); a race at worst parses twice.
 */
private val actionCardSpecCache = atomic(emptyMap<String, ActionCardSpecCard?>())

@RaftCoreInternalApi fun cachedActionCardSpec(json: String): ActionCardSpecCard? {
    val snapshot = actionCardSpecCache.value
    if (json in snapshot) return snapshot[json]
    val card = runCatching { threadActionCardJson.parseToJsonElement(json) }.getOrNull()?.let(::parseActionCardSpec)
    actionCardSpecCache.update { current ->
        LinkedHashMap(current).apply {
            put(json, card)
            while (size > ACTION_CARD_SPEC_CACHE_SIZE) remove(keys.first())
        }
    }
    return card
}

@RaftCoreInternalApi fun WireActionCardAction.toWireJsonObject(): JsonObject =
    threadActionCardJson.encodeToJsonElement(WireActionCardAction.serializer(), this).jsonObject

@RaftCoreInternalApi fun ThreadActionCard.toMessageMetadata(): Map<String, String> =
    buildMap {
        putString("kind", "action-card")
        putString("type", type)
        putString("state", state)
        putString("name", name)
        putString("description", description)
        putString("visibility", visibility)
        putString("channel", channel)
        putString("suggestedComputer", suggestedComputer)
        putString("requiredComputer", requiredComputer)
        putString("suggestedRuntime", suggestedRuntime)
        putString("suggestedModel", suggestedModel)
        putString("suggestedEffort", suggestedEffort)
        putStringMap("suggestedEnvVars", suggestedEnvVars)
        putString("hosting", hosting)
        putString("model", model)
        putList("humans", humans)
        putList("agents", agents)
        putList("initialHumans", initialHumans)
        putList("initialAgents", initialAgents)
        putString("draftHint", draftHint)
        putString("executedAt", executedAt)
        putString("executedByUserName", executedByUserName)
        putString("executedByUserId", executedByUserId)
        putString("resultKind", resultKind)
        putString("resultOutcome", resultOutcome)
        putString("resultNote", resultNote)
        putString("resultTicketId", resultTicketId)
        putString("resultSource", resultSource)
        putString("resultId", resultId)
        putString("resultTargetMachineId", resultTargetMachineId)
        putString("batchId", batchId)
        putString("resultBatchState", resultBatchState)
        putString("resultName", resultName)
        putString("resultChannelName", resultChannelName)
        putList("resultAddedHumanIds", resultAddedHumanIds)
        putList("resultAddedAgentIds", resultAddedAgentIds)
        putString("requestId", requestId)
        putString("agentId", agentId)
        putString("agentName", agentName)
        putString("mcpServerId", mcpServerId)
        putString("clientId", clientId)
        putString("clientKey", clientKey)
        putString("clientName", clientName)
        putString("clientNameSha256", clientNameSha256)
        putList("scopes", scopes)
        putNullableList("installScopes", installScopes)
        putNullableList("installGroups", installGroups)
        putString("installTextRevisionId", installTextRevisionId)
        installText?.let {
            put("${ActionCardMetadataPrefix}installText", threadActionCardJson.encodeToString(ThreadActionCardInstallText.serializer(), it))
        }
        putString("targetAgent", targetAgent)
        putMetadataItems("metadataItems", metadataItems)
        putString("presentationTitle", presentationTitle)
        putString("presentationConfirmLabel", presentationConfirmLabel)
        putString("presentationWarning", presentationWarning)
        putBoolean("genericApprovalAllowed", genericApprovalAllowed)
        putString("sourceServerId", sourceServerId)
        putString("targetServerName", targetServerName)
        putString("confirmationVersion", confirmationVersion?.toString())
        putString("presentationCard", presentationCardJson)
        putString("expiresAt", expiresAt)
        putString("requesterUserId", requesterUserId)
        putString("requesterAgentId", requesterAgentId)
        putString("questionAddresseeUserId", questionAddresseeUserId)
        putString("questionAddresseeHandle", questionAddresseeHandle)
        putString("questionExpiresInMinutes", questionExpiresInMinutes?.toString())
        if (questionHasPages) putBoolean("questionHasPages", true)
        if (questionAsksAnyone) putBoolean("questionAsksAnyone", true)
        if (questions.isNotEmpty()) {
            put("${ActionCardMetadataPrefix}questions", threadActionCardJson.encodeToString(ListSerializer(ThreadActionCardQuestion.serializer()), questions))
        }
        if (answererCanClose) putBoolean("answererCanClose", true)
        putString("closedAt", closedAt)
        closedBy?.let {
            put("${ActionCardMetadataPrefix}closedBy", threadActionCardJson.encodeToString(ThreadActionCardClosedBy.serializer(), it))
        }
        handledBy?.let {
            put("${ActionCardMetadataPrefix}handledBy", threadActionCardJson.encodeToString(ThreadActionCardHandledBy.serializer(), it))
        }
        putString("seatsAddCount", seatsAddCount?.toString())
        seatsAddPurpose?.let {
            put("${ActionCardMetadataPrefix}seatsAddPurpose", threadActionCardJson.encodeToString(SeatsAddPurpose.serializer(), it))
        }
        putString("externalInviteAddresses", externalInviteAddresses?.toString())
        putString("resultAddresses", resultAddresses?.toString())
        putString("resultSetupUrl", resultSetupUrl)
        seatOutcome?.let {
            put("${ActionCardMetadataPrefix}seatOutcome", threadActionCardJson.encodeToString(ThreadActionCardSeatOutcome.serializer(), it))
        }
        putString("externalAgentRunBy", externalAgentRunBy)
        putList("externalAgentChannels", externalAgentChannels)
        putString("resultRunBy", resultRunBy)
        putList("resultChannelIds", resultChannelIds)
        putString("resultLogin", resultLogin)
        putString("resultLoginClaimExpiresAt", resultLoginClaimExpiresAt)
    }

/** True when the projected message metadata carries an action card (any type). */
@RaftCoreInternalApi fun messageMetadataHasActionCard(metadata: Map<String, String>): Boolean =
    metadata["${ActionCardMetadataPrefix}kind"] == "action-card"

/** True when [this] action card is in a terminal state (`executed`, `withdrawn`, `expired`, `closed`, `declined`). */
@RaftCoreInternalApi val ThreadActionCard.isTerminalState: Boolean
    get() = isExecuted || isWithdrawn || isExpired || isClosed || isDeclined

/**
 * True when [held] is an action card in a terminal state (`executed`, `withdrawn`, `expired`,
 * `closed`) and [incoming] would regress it to a non-terminal state (web
 * `isRegressingActionCardState`, slock #16473): an older open copy must never reopen an ended card.
 */
@RaftCoreInternalApi fun isRegressingActionCardState(held: Map<String, String>, incoming: Map<String, String>): Boolean {
    val heldCard = actionCardFromMessageMetadata(held) ?: return false
    val incomingCard = actionCardFromMessageMetadata(incoming) ?: return false
    return heldCard.isTerminalState && !incomingCard.isTerminalState
}

/**
 * True when [incoming] is an older copy of the action card [held] carries, which must not replace
 * it (Hands 2d3ecca4): an answered question card flickered folded → open → folded as a refresh or
 * catch-up copy read before the answer landed after it. Older is, against a card that has ended:
 * - a copy that is not ended ([isRegressingActionCardState]), unless it carries a newer
 *   `confirmationVersion` (message-sync-core `isRegressingActionCardState`);
 * - the same ended state without the server's `executedAt` while the held one has it (a card the
 *   client rebuilt after its own execute);
 * - the same ended state whose `presentation.card` carries no `result` while the held one does
 *   (the answers, a question card's record line).
 * A copy of another ended state (executed vs expired) is the server's word and replaces it.
 */
@RaftCoreInternalApi fun isOlderActionCardCopy(held: Map<String, String>, incoming: Map<String, String>): Boolean {
    val heldCard = actionCardFromMessageMetadata(held) ?: return false
    val incomingCard = actionCardFromMessageMetadata(incoming) ?: return false
    return heldCard.isNewerThan(incomingCard)
}

/** [isOlderActionCardCopy] on cards: whether [this] (held) is newer than [incoming]. */
@RaftCoreInternalApi fun ThreadActionCard.isNewerThan(incoming: ThreadActionCard): Boolean {
    if (!isTerminalState) return false
    if (!incoming.isTerminalState) {
        val heldVersion = confirmationVersion
        val incomingVersion = incoming.confirmationVersion
        return !(heldVersion != null && incomingVersion != null && heldVersion >= 0 && incomingVersion > heldVersion)
    }
    if (!state.equals(incoming.state, ignoreCase = true)) return false
    if (isExecuted && executedAt != null && incoming.executedAt == null) return true
    return presentationCard?.result != null && incoming.presentationCard?.result == null
}

@RaftCoreInternalApi fun actionCardFromMessageMetadata(metadata: Map<String, String>): ThreadActionCard? {
    if (metadata["${ActionCardMetadataPrefix}kind"] != "action-card") return null
    val type = metadata["${ActionCardMetadataPrefix}type"]?.takeIf { it.isNotBlank() } ?: return null
    return ThreadActionCard(
        type = type,
        state = metadata["${ActionCardMetadataPrefix}state"]?.takeIf { it.isNotBlank() } ?: "prepared",
        name = metadata["${ActionCardMetadataPrefix}name"].orEmpty(),
        description = metadata["${ActionCardMetadataPrefix}description"]?.takeIf { it.isNotBlank() },
        visibility = metadata["${ActionCardMetadataPrefix}visibility"]?.takeIf { it.isNotBlank() },
        channel = metadata["${ActionCardMetadataPrefix}channel"]?.takeIf { it.isNotBlank() },
        suggestedComputer = metadata["${ActionCardMetadataPrefix}suggestedComputer"]?.takeIf { it.isNotBlank() },
        requiredComputer = metadata["${ActionCardMetadataPrefix}requiredComputer"]?.takeIf { it.isNotBlank() },
        suggestedRuntime = metadata["${ActionCardMetadataPrefix}suggestedRuntime"]?.trim()?.takeIf { it.isNotEmpty() },
        suggestedModel = createAgentSuggestedModelOrNull(metadata["${ActionCardMetadataPrefix}suggestedModel"]),
        suggestedEffort = createAgentSuggestedEffortOrNull(metadata["${ActionCardMetadataPrefix}suggestedEffort"]),
        suggestedEnvVars = metadata.decodeStringMap("suggestedEnvVars"),
        hosting =
            metadata["${ActionCardMetadataPrefix}hosting"]
                ?.trim()
                ?.lowercase()
                ?.takeIf { it == "computer" || it == "antiproton" },
        model = metadata["${ActionCardMetadataPrefix}model"]?.trim()?.takeIf { it.isNotEmpty() },
        humans = metadata.decodeList("humans"),
        agents = metadata.decodeList("agents"),
        initialHumans = metadata.decodeList("initialHumans"),
        initialAgents = metadata.decodeList("initialAgents"),
        draftHint = metadata["${ActionCardMetadataPrefix}draftHint"]?.takeIf { it.isNotBlank() },
        executedAt = metadata["${ActionCardMetadataPrefix}executedAt"]?.takeIf { it.isNotBlank() },
        executedByUserName = metadata["${ActionCardMetadataPrefix}executedByUserName"]?.takeIf { it.isNotBlank() },
        executedByUserId = metadata["${ActionCardMetadataPrefix}executedByUserId"]?.takeIf { it.isNotBlank() },
        resultKind = metadata["${ActionCardMetadataPrefix}resultKind"]?.takeIf { it.isNotBlank() },
        resultOutcome = metadata["${ActionCardMetadataPrefix}resultOutcome"]?.takeIf { it.isNotBlank() },
        resultNote = metadata["${ActionCardMetadataPrefix}resultNote"]?.takeIf { it.isNotBlank() },
        resultTicketId = metadata["${ActionCardMetadataPrefix}resultTicketId"]?.takeIf { it.isNotBlank() },
        resultSource = metadata["${ActionCardMetadataPrefix}resultSource"]?.takeIf { it.isNotBlank() },
        resultId = metadata["${ActionCardMetadataPrefix}resultId"]?.takeIf { it.isNotBlank() },
        resultTargetMachineId = metadata["${ActionCardMetadataPrefix}resultTargetMachineId"]?.takeIf { it.isNotBlank() },
        batchId = metadata["${ActionCardMetadataPrefix}batchId"]?.takeIf { it.isNotBlank() },
        resultBatchState = metadata["${ActionCardMetadataPrefix}resultBatchState"]?.takeIf { it.isNotBlank() },
        resultName = metadata["${ActionCardMetadataPrefix}resultName"]?.takeIf { it.isNotBlank() },
        resultChannelName = metadata["${ActionCardMetadataPrefix}resultChannelName"]?.takeIf { it.isNotBlank() },
        resultAddedHumanIds = metadata.decodeList("resultAddedHumanIds"),
        resultAddedAgentIds = metadata.decodeList("resultAddedAgentIds"),
        requestId = metadata["${ActionCardMetadataPrefix}requestId"]?.takeIf { it.isNotBlank() },
        agentId = metadata["${ActionCardMetadataPrefix}agentId"]?.takeIf { it.isNotBlank() },
        agentName = metadata["${ActionCardMetadataPrefix}agentName"]?.takeIf { it.isNotBlank() },
        mcpServerId = metadata["${ActionCardMetadataPrefix}mcpServerId"]?.takeIf { it.isNotBlank() },
        clientId = metadata["${ActionCardMetadataPrefix}clientId"]?.takeIf { it.isNotBlank() },
        clientKey = metadata["${ActionCardMetadataPrefix}clientKey"]?.takeIf { it.isNotBlank() },
        clientName = metadata["${ActionCardMetadataPrefix}clientName"]?.takeIf { it.isNotBlank() },
        clientNameSha256 = metadata["${ActionCardMetadataPrefix}clientNameSha256"]?.trim()?.lowercase()?.takeIf { it.isNotEmpty() },
        scopes = metadata.decodeList("scopes"),
        installScopes = metadata.decodeNullableList("installScopes"),
        installGroups = metadata.decodeNullableList("installGroups"),
        installTextRevisionId = metadata["${ActionCardMetadataPrefix}installTextRevisionId"]?.takeIf { it.isNotBlank() },
        installText =
            metadata["${ActionCardMetadataPrefix}installText"]?.let { raw ->
                runCatching { threadActionCardJson.decodeFromString(ThreadActionCardInstallText.serializer(), raw) }.getOrNull()
            },
        targetAgent = metadata["${ActionCardMetadataPrefix}targetAgent"]?.takeIf { it.isNotBlank() },
        metadataItems = metadata.decodeMetadataItems("metadataItems"),
        presentationTitle = metadata["${ActionCardMetadataPrefix}presentationTitle"]?.takeIf { it.isNotBlank() },
        presentationConfirmLabel = metadata["${ActionCardMetadataPrefix}presentationConfirmLabel"]?.takeIf { it.isNotBlank() },
        presentationWarning = metadata["${ActionCardMetadataPrefix}presentationWarning"]?.takeIf { it.isNotBlank() },
        genericApprovalAllowed =
            metadata["${ActionCardMetadataPrefix}genericApprovalAllowed"]?.equals("true", ignoreCase = true) == true,
        sourceServerId = metadata["${ActionCardMetadataPrefix}sourceServerId"]?.takeIf { it.isNotBlank() },
        targetServerName = metadata["${ActionCardMetadataPrefix}targetServerName"]?.takeIf { it.isNotBlank() },
        confirmationVersion = metadata["${ActionCardMetadataPrefix}confirmationVersion"]?.toIntOrNull(),
        presentationCardJson = metadata["${ActionCardMetadataPrefix}presentationCard"]?.takeIf { it.isNotBlank() },
        expiresAt = metadata["${ActionCardMetadataPrefix}expiresAt"]?.takeIf { it.isNotBlank() },
        requesterUserId = metadata["${ActionCardMetadataPrefix}requesterUserId"]?.takeIf { it.isNotBlank() },
        requesterAgentId = metadata["${ActionCardMetadataPrefix}requesterAgentId"]?.takeIf { it.isNotBlank() },
        questionAddresseeUserId = metadata["${ActionCardMetadataPrefix}questionAddresseeUserId"]?.takeIf { it.isNotBlank() },
        questionAddresseeHandle = metadata["${ActionCardMetadataPrefix}questionAddresseeHandle"]?.takeIf { it.isNotBlank() },
        questionExpiresInMinutes = metadata["${ActionCardMetadataPrefix}questionExpiresInMinutes"]?.toIntOrNull(),
        questionHasPages = metadata["${ActionCardMetadataPrefix}questionHasPages"]?.equals("true", ignoreCase = true) == true,
        questionAsksAnyone = metadata["${ActionCardMetadataPrefix}questionAsksAnyone"]?.equals("true", ignoreCase = true) == true,
        questions =
            metadata["${ActionCardMetadataPrefix}questions"]?.let { raw ->
                runCatching { threadActionCardJson.decodeFromString(ListSerializer(ThreadActionCardQuestion.serializer()), raw) }.getOrNull()
            }.orEmpty(),
        answererCanClose = metadata["${ActionCardMetadataPrefix}answererCanClose"]?.equals("true", ignoreCase = true) == true,
        closedAt = metadata["${ActionCardMetadataPrefix}closedAt"]?.takeIf { it.isNotBlank() },
        closedBy =
            metadata["${ActionCardMetadataPrefix}closedBy"]?.let { raw ->
                runCatching { threadActionCardJson.decodeFromString(ThreadActionCardClosedBy.serializer(), raw) }.getOrNull()
            },
        handledBy =
            metadata["${ActionCardMetadataPrefix}handledBy"]?.let { raw ->
                runCatching { threadActionCardJson.decodeFromString(ThreadActionCardHandledBy.serializer(), raw) }
                    .getOrNull()
                    ?.takeIf { it.messageId.isNotBlank() && it.userId.isNotBlank() && it.handle.isNotBlank() }
            },
        seatsAddCount = metadata["${ActionCardMetadataPrefix}seatsAddCount"]?.toIntOrNull(),
        seatsAddPurpose =
            metadata["${ActionCardMetadataPrefix}seatsAddPurpose"]?.let { raw ->
                runCatching { threadActionCardJson.decodeFromString(SeatsAddPurpose.serializer(), raw) }.getOrNull()
            },
        externalInviteAddresses = metadata["${ActionCardMetadataPrefix}externalInviteAddresses"]?.toIntOrNull()?.takeIf { it >= 0 },
        resultAddresses = metadata["${ActionCardMetadataPrefix}resultAddresses"]?.toIntOrNull()?.takeIf { it >= 0 },
        resultSetupUrl = metadata["${ActionCardMetadataPrefix}resultSetupUrl"]?.trim()?.takeIf { it.isNotBlank() },
        seatOutcome =
            metadata["${ActionCardMetadataPrefix}seatOutcome"]?.let { raw ->
                runCatching { threadActionCardJson.decodeFromString(ThreadActionCardSeatOutcome.serializer(), raw) }.getOrNull()
            },
        externalAgentRunBy = metadata["${ActionCardMetadataPrefix}externalAgentRunBy"]?.takeIf { it.isNotBlank() },
        externalAgentChannels = metadata.decodeList("externalAgentChannels"),
        resultRunBy = metadata["${ActionCardMetadataPrefix}resultRunBy"]?.takeIf { it.isNotBlank() },
        resultChannelIds = metadata.decodeList("resultChannelIds"),
        resultLogin = metadata["${ActionCardMetadataPrefix}resultLogin"]?.takeIf { it.isNotBlank() },
        resultLoginClaimExpiresAt = metadata["${ActionCardMetadataPrefix}resultLoginClaimExpiresAt"]?.takeIf { it.isNotBlank() },
    )
}

@RaftCoreInternalApi fun ThreadActionCard.withExecutedAgent(id: String, name: String, executedByUserName: String? = null): ThreadActionCard =
    copy(
        state = "executed",
        executedByUserName = executedByUserName ?: this.executedByUserName,
        resultKind = "agent",
        resultId = id,
        resultName = name
    )

@RaftCoreInternalApi fun ThreadActionCard.withExecutedChannel(id: String, name: String, executedByUserName: String? = null): ThreadActionCard =
    copy(
        state = "executed",
        executedByUserName = executedByUserName ?: this.executedByUserName,
        resultKind = "channel",
        resultId = id,
        resultName = name
    )

@RaftCoreInternalApi fun ThreadActionCard.withExecutedChannelMembers(
    channelId: String,
    channelName: String,
    addedHumanIds: List<String>,
    addedAgentIds: List<String>,
    executedByUserName: String? = null
): ThreadActionCard =
    copy(
        state = "executed",
        executedByUserName = executedByUserName ?: this.executedByUserName,
        resultKind = "channel-members",
        resultId = channelId,
        resultChannelName = channelName,
        resultAddedHumanIds = addedHumanIds,
        resultAddedAgentIds = addedAgentIds
    )

@RaftCoreInternalApi fun ThreadActionCard.withExecutedAgentMigration(
    agentId: String,
    targetMachineId: String,
    executedByUserName: String? = null
): ThreadActionCard =
    copy(
        state = "executed",
        executedByUserName = executedByUserName ?: this.executedByUserName,
        resultKind = "agent-migration",
        resultId = agentId,
        resultTargetMachineId = targetMachineId
    )

@RaftCoreInternalApi fun ThreadActionCard.withExecutedExternalInvites(
    channelId: String,
    addresses: Int,
    executedByUserName: String? = null,
): ThreadActionCard =
    copy(
        state = "executed",
        executedByUserName = executedByUserName ?: this.executedByUserName,
        resultKind = "external-invites",
        resultId = channelId,
        resultAddresses = addresses.coerceAtLeast(0),
    )

@RaftCoreInternalApi fun ThreadActionCard.withExecutedMcpConnection(
    mcpServerId: String,
    agentId: String,
    executedByUserName: String? = null,
): ThreadActionCard =
    copy(
        state = "executed",
        executedByUserName = executedByUserName ?: this.executedByUserName,
        mcpServerId = mcpServerId,
        agentId = agentId,
        resultKind = "mcp-connection",
        resultId = agentId,
    )

/**
 * Resolves the MCP App id on an `integration:connect_mcp` card: prefers [ThreadActionCard.mcpServerId]
 * (REST / metadata), falling back to [ThreadActionCard.metadataItems] if a projected carrier dropped
 * the top-level action key.
 */
@RaftCoreInternalApi val ThreadActionCard.resolvedMcpServerId: String?
    get() =
        mcpServerId?.trim()?.takeIf { it.isNotEmpty() }
            ?: metadataItems.firstOrNull { it.key.equals("mcpServerId", ignoreCase = true) }?.value?.trim()?.takeIf { it.isNotEmpty() }

@RaftCoreInternalApi const val ChannelInviteExternalActionCardType = "channel:invite_external"

@RaftCoreInternalApi fun ThreadActionCard.isInviteExternalAction(): Boolean =
    type.equals(ChannelInviteExternalActionCardType, ignoreCase = true)

/**
 * `agent:create_external` (botiverse/slock #18640 / #18647, #raft-architecture:#64): an agent
 * proposes a new external agent. Confirmed only through the native external agent dialog
 * (`POST /api/actions/:messageId/create-external-agent`), never by a generic execute or
 * `mark-executed`.
 */
@RaftCoreInternalApi const val AgentCreateExternalActionCardType = "agent:create_external"

@RaftCoreInternalApi fun ThreadActionCard.isAgentCreateExternalAction(): Boolean =
    type.equals(AgentCreateExternalActionCardType, ignoreCase = true)

@RaftCoreInternalApi const val AgentMigrateActionCardType = "agent:migrate"

@RaftCoreInternalApi fun ThreadActionCard.isAgentMigrateAction(): Boolean =
    type.equals(AgentMigrateActionCardType, ignoreCase = true)

/**
 * `agent:migrate_batch`: confirmed in the native batch migration dialog (`schemaVersion 10`,
 * `slock #17520`, `#wg-mobile-sync:#398`), never by a generic inline execute or client
 * `mark-executed` (the server marks the card executed on `POST /agent-migration-batches/:id/confirm`).
 */
@RaftCoreInternalApi const val AgentMigrateBatchActionCardType = "agent:migrate_batch"

@RaftCoreInternalApi fun ThreadActionCard.isAgentMigrateBatchAction(): Boolean =
    type.equals(AgentMigrateBatchActionCardType, ignoreCase = true)

/**
 * `feedback:submit`: never executed inline (the server refuses a generic execute); it is sent from
 * the feedback form, which in the App is the native feedback form on the card's draft (see
 * `raftFeedbackCardEntryOrNull`).
 */
@RaftCoreInternalApi fun ThreadActionCard.isFeedbackSubmitAction(): Boolean =
    type.equals(FeedbackSubmitActionCardType, ignoreCase = true)

@RaftCoreInternalApi const val FeedbackSubmitActionCardType = "feedback:submit"

@RaftCoreInternalApi fun ThreadActionCard.isSupportedCommitAction(): Boolean =
    type.equals("agent:create", ignoreCase = true) ||
        isAgentMigrateAction() ||
        isAgentMigrateBatchAction() ||
        type.equals("channel:create", ignoreCase = true) ||
        type.equals("channel:add_member", ignoreCase = true) ||
        type.equals("integration:approve_agent_login", ignoreCase = true) ||
        isInstallMarketplaceAppAction() ||
        isGenericInlineCommitAction()

/**
 * Whether this app can act on the card's button itself: reconfirm it, run it, or open the native
 * feedback form ([feedbackEntryEnabled]). Otherwise the card offers "Open on the web".
 */
@RaftCoreInternalApi fun ThreadActionCard.runsInApp(feedbackEntryEnabled: Boolean): Boolean =
    needsReconfirmation || isSupportedCommitAction() || (feedbackEntryEnabled && isFeedbackSubmitAction() && !isExecuted)

@RaftCoreInternalApi const val InstallMarketplaceAppActionCardType = "integration:install_marketplace_app"

/**
 * `integration:connect_mcp`: an agent has no authorized connection to an MCP App. The web grants
 * one in a picker it mounts under the card (`McpConnectCardSlot`); the App has none, so the card
 * opens on the web (`genericApprovalAllowed: false`).
 */
@RaftCoreInternalApi const val ConnectMcpActionCardType = "integration:connect_mcp"

@RaftCoreInternalApi fun ThreadActionCard.isConnectMcpAction(): Boolean = type.equals(ConnectMcpActionCardType, ignoreCase = true)

/**
 * Addressed `integration:connect_mcp` card asking one specific member for their own personal
 * account (`action.addressee: { kind: "user", userId }`, `slock#17647` / `#17657`, `#wg-apps-ux:#46`).
 */
@RaftCoreInternalApi val ThreadActionCard.isMcpAccountRequestAction: Boolean
    get() = isConnectMcpAction() && !questionAddresseeUserId.isNullOrBlank()

/** Whether [this] addressed MCP account-request card asks [viewerUserId] specifically. */
@RaftCoreInternalApi fun ThreadActionCard.mcpAccountRequestAsksViewer(viewerUserId: String?): Boolean {
    if (!isMcpAccountRequestAction) return false
    val addressee = questionAddresseeUserId?.trim()?.takeIf { it.isNotEmpty() } ?: return false
    val viewer = viewerUserId?.trim()?.takeIf { it.isNotEmpty() } ?: return false
    return addressee.equals(viewer, ignoreCase = true)
}

/**
 * `integration:install_marketplace_app` (web `InstallAppCardDialog`, audit V-85): installing
 * approves the app's whole declared set on this Server, not just this login's scopes, so the
 * card's button opens a confirmation of the set bound to the card; only that dialog's Install
 * executes it. The server marks it `genericApprovalAllowed`, so it must never fall into the
 * generic one-tap execute.
 */
@RaftCoreInternalApi fun ThreadActionCard.isInstallMarketplaceAppAction(): Boolean =
    type.equals(InstallMarketplaceAppActionCardType, ignoreCase = true)

/** The prompt text bound to an install card (web `readInstallCardPromptText`); null when none. */
@RaftCoreInternalApi val ThreadActionCard.boundInstallText: ThreadActionCardInstallText?
    get() = installText.takeIf { installTextRevisionId != null }

/** The server bound the install set to the card; a card prepared before that can't be installed (409). */
@RaftCoreInternalApi val ThreadActionCard.installSetBound: Boolean
    get() = installScopes != null && installGroups != null

/**
 * Server-prepared operation cards are canonical, human-commit requests. A
 * newer server action can therefore use the generic execute endpoint before
 * mobile has a bespoke renderer. The one historical update-card type is
 * deliberately terminal on the server (HTTP 410), so an old carrier must not
 * regain an enabled button through this fallback.
 */
@RaftCoreInternalApi fun ThreadActionCard.isGenericInlineCommitAction(): Boolean =
    type.isNotBlank() &&
        !type.equals("agent:create", ignoreCase = true) &&
        !isAgentMigrateAction() &&
        !isAgentMigrateBatchAction() &&
        !type.equals("channel:create", ignoreCase = true) &&
        !type.equals("channel:add_member", ignoreCase = true) &&
        !isInviteExternalAction() &&
        !type.equals("integration:approve_agent_login", ignoreCase = true) &&
        !type.equals("integration:update_app_registration", ignoreCase = true) &&
        !isInstallMarketplaceAppAction() &&
        (
            genericApprovalAllowed ||
                type.equals("integration:register_app", ignoreCase = true) ||
                type.equals("integration:recover_app_owner", ignoreCase = true)
        )

private fun MutableMap<String, String>.putString(key: String, value: String?) {
    val normalized = value?.takeIf { it.isNotBlank() } ?: return
    put("$ActionCardMetadataPrefix$key", normalized)
}

private fun MutableMap<String, String>.putList(key: String, value: List<String>) {
    if (value.isEmpty()) return
    put("$ActionCardMetadataPrefix$key", threadActionCardJson.encodeToString(ListSerializer(String.serializer()), value))
}

private fun MutableMap<String, String>.putStringMap(key: String, value: Map<String, String>) {
    if (value.isEmpty()) return
    put("$ActionCardMetadataPrefix$key", threadActionCardJson.encodeToString(MapSerializer(String.serializer(), String.serializer()), value))
}

/** Like [putList], but an empty list is kept ("[]"): absent and empty mean different things. */
private fun MutableMap<String, String>.putNullableList(key: String, value: List<String>?) {
    if (value == null) return
    put("$ActionCardMetadataPrefix$key", threadActionCardJson.encodeToString(ListSerializer(String.serializer()), value))
}

private fun MutableMap<String, String>.putBoolean(key: String, value: Boolean) {
    if (value) put("$ActionCardMetadataPrefix$key", "true")
}

private fun MutableMap<String, String>.putMetadataItems(key: String, value: List<ThreadActionCardMetadataItem>) {
    if (value.isEmpty()) return
    put(
        "$ActionCardMetadataPrefix$key",
        threadActionCardJson.encodeToString(ListSerializer(ThreadActionCardMetadataItem.serializer()), value)
    )
}

private fun Map<String, String>.decodeList(key: String): List<String> {
    val raw = this["$ActionCardMetadataPrefix$key"]?.takeIf { it.isNotBlank() } ?: return emptyList()
    return try {
        threadActionCardJson.decodeFromString(ListSerializer(String.serializer()), raw)
    } catch (_: SerializationException) {
        raw.split(",").map { it.trim() }.filter { it.isNotBlank() }
    }
}

private fun Map<String, String>.decodeNullableList(key: String): List<String>? {
    if (!containsKey("$ActionCardMetadataPrefix$key")) return null
    return decodeList(key)
}

private fun Map<String, String>.decodeStringMap(key: String): Map<String, String> {
    val raw = this["$ActionCardMetadataPrefix$key"]?.takeIf { it.isNotBlank() } ?: return emptyMap()
    return try {
        threadActionCardJson.decodeFromString(MapSerializer(String.serializer(), String.serializer()), raw)
    } catch (_: SerializationException) {
        emptyMap()
    }
}

private fun Map<String, String>.decodeMetadataItems(key: String): List<ThreadActionCardMetadataItem> {
    val raw = this["$ActionCardMetadataPrefix$key"]?.takeIf { it.isNotBlank() } ?: return emptyList()
    return try {
        threadActionCardJson.decodeFromString(ListSerializer(ThreadActionCardMetadataItem.serializer()), raw)
    } catch (_: SerializationException) {
        emptyList()
    }
}

private val sensitiveActionCardFieldFragments =
    listOf(
        "secret",
        "token",
        "password",
        "credential",
        "authorization",
        "privatekey",
        "private_key",
        "accesstoken",
        "access_token",
        "refreshtoken",
        "refresh_token",
    )

private fun JsonObject.toSafeActionCardMetadataItems(): List<ThreadActionCardMetadataItem> =
    entries
        .asSequence()
        .filterNot { (key, _) -> key.equals("type", ignoreCase = true) || key.equals("draftHint", ignoreCase = true) }
        .take(24)
        .map { (key, element) ->
            val sensitive = key.isSensitiveActionCardField()
            ThreadActionCardMetadataItem(
                key = key,
                value = if (sensitive) "Hidden" else element.toSafeActionCardDisplayValue(),
                redacted = sensitive,
            )
        }
        .filter { item -> item.value.isNotBlank() }
        .toList()

private fun List<ThreadActionCardMetadataItem>.toSafeServerPresentationItems(): List<ThreadActionCardMetadataItem> =
    asSequence()
        .filter { item -> item.key.isNotBlank() }
        .take(24)
        .map { item ->
            val sensitive = item.redacted || item.key.isSensitiveActionCardField()
            item.copy(
                value = if (sensitive) "Hidden" else item.value.take(500),
                redacted = sensitive,
            )
        }
        .filter { item -> item.value.isNotBlank() }
        .toList()

private fun JsonElement.toSafeActionCardDisplayValue(): String {
    val rendered =
        when (this) {
            JsonNull -> "-"
            is JsonPrimitive -> content
            is JsonArray -> joinToString(", ") { child -> child.toSafeActionCardDisplayValue() }
            is JsonObject ->
                entries.joinToString(", ") { (key, value) ->
                    "$key: ${if (key.isSensitiveActionCardField()) "Hidden" else value.toSafeActionCardDisplayValue()}"
                }
        }
    return if (rendered.length <= 500) rendered else rendered.take(497) + "..."
}

private fun String.isSensitiveActionCardField(): Boolean {
    val normalized = lowercase().replace("-", "").replace(".", "")
    return sensitiveActionCardFieldFragments.any { fragment -> normalized.contains(fragment) }
}

private fun firstNonBlank(vararg values: String?): String? =
    values.firstOrNull { !it.isNullOrBlank() }?.trim()
