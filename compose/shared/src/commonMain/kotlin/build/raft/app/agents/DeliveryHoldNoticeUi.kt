package build.raft.app

import androidx.compose.runtime.Composable
import build.raft.app.data.DeliveryHoldNotice
import build.raft.app.members.memberRemovalImpactJoinLocalized
import build.raft.app.model.AgentCredentialHoldReason
import build.raft.app.model.AgentDeliveryHoldReason
import build.raft.app.model.AgentProviderLimitHoldKind
import build.raft.app.model.RaftTimeContext
import build.raft.app.resources.Res
import build.raft.app.resources.agent_delivery_hold_notice_cause_billing
import build.raft.app.resources.agent_delivery_hold_notice_cause_model_access
import build.raft.app.resources.agent_delivery_hold_notice_cause_model_limit
import build.raft.app.resources.agent_delivery_hold_notice_cause_provider_limit
import build.raft.app.resources.agent_delivery_hold_notice_cause_rate_limited
import build.raft.app.resources.agent_delivery_hold_notice_cause_sign_in_invalid
import build.raft.app.resources.agent_delivery_hold_notice_cause_sign_in_rejected
import build.raft.app.resources.agent_delivery_hold_notice_cause_usage_limit
import build.raft.app.resources.agent_delivery_hold_notice_cause_window_limit
import build.raft.app.resources.agent_delivery_hold_notice_held_long_one
import build.raft.app.resources.agent_delivery_hold_notice_held_long_other
import build.raft.app.resources.agent_delivery_hold_notice_models
import build.raft.app.resources.agent_delivery_hold_notice_recovered_one
import build.raft.app.resources.agent_delivery_hold_notice_recovered_other
import build.raft.app.resources.agent_delivery_hold_notice_resets_around
import build.raft.app.resources.agent_delivery_hold_notice_resets_later
import build.raft.app.resources.agent_delivery_hold_notice_sentences
import build.raft.app.resources.agent_delivery_hold_notice_sign_in_again
import build.raft.app.resources.member_removal_impact_list_more
import build.raft.app.resources.stringResource

/**
 * Localized owner notice of a long delivery hold (web `deliveryHoldNoticeLine`,
 * `packages/web/src/components/channel/deliveryHoldNotice.ts`, botiverse/slock #17582),
 * formatted in the reader's language, time zone, and 12h/24h clock.
 */
@Composable
internal fun deliveryHoldNoticeLine(
    notice: DeliveryHoldNotice,
    timeContext: RaftTimeContext? = null,
): String {
    when (notice) {
        is DeliveryHoldNotice.Recovered -> {
            val agents = memberRemovalImpactJoinLocalized(notice.agents.map { "@${it.name}" })
            val time = raftLocalizedShortDateTime(notice.noticeAtMs, timeContext)
            val res =
                if (notice.agents.size == 1) {
                    Res.string.agent_delivery_hold_notice_recovered_one
                } else {
                    Res.string.agent_delivery_hold_notice_recovered_other
                }
            return stringResource(res, time, agents, notice.computerName)
        }
        is DeliveryHoldNotice.HeldLong -> {
            val agents = memberRemovalImpactJoinLocalized(notice.agents.map { "@${it.name}" })
            val cause = deliveryHoldNoticeCause(notice)
            val heldRes =
                if (notice.agents.size == 1) {
                    Res.string.agent_delivery_hold_notice_held_long_one
                } else {
                    Res.string.agent_delivery_hold_notice_held_long_other
                }
            val held = stringResource(heldRes, agents, notice.computerName, cause)
            val distinctModels =
                notice.agents
                    .map { agent ->
                        val runtimeName = observeAgentRuntimeDisplayName(agent.runtime)
                        val agentModel = agent.model
                        if (agentModel != null) "$runtimeName $agentModel" else runtimeName
                    }
                    .distinct()
            val modelsJoined = deliveryHoldJoinModelsLocalized(distinctModels)
            val modelsLine = stringResource(Res.string.agent_delivery_hold_notice_models, modelsJoined)
            val untilMs = notice.untilMs
            val next =
                when {
                    notice.reason == AgentDeliveryHoldReason.CredentialInvalid ->
                        stringResource(Res.string.agent_delivery_hold_notice_sign_in_again)
                    untilMs != null ->
                        stringResource(
                            Res.string.agent_delivery_hold_notice_resets_around,
                            raftLocalizedShortDateTime(untilMs, timeContext),
                        )
                    else ->
                        stringResource(Res.string.agent_delivery_hold_notice_resets_later)
                }
            return stringResource(Res.string.agent_delivery_hold_notice_sentences, held, modelsLine, next)
        }
    }
}

@Composable
private fun deliveryHoldNoticeCause(notice: DeliveryHoldNotice.HeldLong): String =
    when (notice.reason) {
        AgentDeliveryHoldReason.CredentialInvalid ->
            when (notice.credentialDetail) {
                AgentCredentialHoldReason.UserReauth ->
                    stringResource(Res.string.agent_delivery_hold_notice_cause_sign_in_rejected)
                AgentCredentialHoldReason.UserModelAccess ->
                    stringResource(Res.string.agent_delivery_hold_notice_cause_model_access)
                AgentCredentialHoldReason.Billing ->
                    stringResource(Res.string.agent_delivery_hold_notice_cause_billing)
                null ->
                    stringResource(Res.string.agent_delivery_hold_notice_cause_sign_in_invalid)
            }
        AgentDeliveryHoldReason.ProviderLimit ->
            when (notice.providerLimitDetail) {
                AgentProviderLimitHoldKind.TransientRateLimit ->
                    stringResource(Res.string.agent_delivery_hold_notice_cause_rate_limited)
                AgentProviderLimitHoldKind.QuotaExhausted -> {
                    val model = notice.model
                    val window = notice.window
                    when {
                        model != null -> {
                            val windowLabel = stringResource(deliveryHoldWindowLabelRes(window, ofModel = true))
                            stringResource(Res.string.agent_delivery_hold_notice_cause_model_limit, model, windowLabel)
                        }
                        window != null -> {
                            val windowLabel = stringResource(deliveryHoldWindowLabelRes(window, ofModel = false))
                            stringResource(Res.string.agent_delivery_hold_notice_cause_window_limit, windowLabel)
                        }
                        else ->
                            stringResource(Res.string.agent_delivery_hold_notice_cause_usage_limit)
                    }
                }
                null ->
                    stringResource(Res.string.agent_delivery_hold_notice_cause_provider_limit)
            }
    }

@Composable
private fun deliveryHoldJoinModelsLocalized(items: List<String>): String {
    if (items.size <= 1) return items.firstOrNull().orEmpty()
    val moreTemplate = stringResource(Res.string.member_removal_impact_list_more, "\u0001", "\u0002")
    return items.reduce { acc, next -> moreTemplate.replace("\u0001", acc).replace("\u0002", next) }
}
