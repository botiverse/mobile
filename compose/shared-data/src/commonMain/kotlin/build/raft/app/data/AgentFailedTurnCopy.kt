package build.raft.app.data

import build.raft.app.model.AgentFailedTurnAuthKind
import build.raft.app.model.AgentFailedTurnFailureClass
import build.raft.app.model.AgentFailedTurnNotice
import build.raft.app.model.AgentFailedTurnRefusalCategory
import build.raft.app.model.formatRaftLocalClock
import build.raft.app.model.parseRaftTimestampEpochMillisOrNull
import kotlin.math.ceil
import kotlin.math.roundToLong

/**
 * Pure presentation projection for Failed Turn Notice & Retry (mirror of web
 * `packages/web/src/components/message/failedTurnCopy.ts` from botiverse/slock #17873 and #17936).
 */

enum class FailedTurnActionKind {
    Retry,
    SignIn,
    ChangeModel,
    OpenSettings,
    ResetSession,
    ViewLogs,
}

/** Localized string templates for all failed-turn notices, actions, hints, and toasts. */
data class AgentFailedTurnStrings(
    val couldntReply: String,
    val stoppedBeforeFinishing: String,
    val outsiderCouldntReply: String,
    val outsiderStoppedBeforeFinishing: String,
    val multipleTriggerOne: String,
    val multipleTriggerOther: String,
    val popoverTitle: String,
    val reasonConnection: String,
    val reasonConnectionFallback: String,
    val reasonProvider: String,
    val reasonProviderFallback: String,
    val reasonTimeout: String,
    val reasonTimeoutFallback: String,
    val reasonRateLimit: String,
    val reasonRateLimitFallback: String,
    val reasonQuotaWithReset: String,
    val reasonQuotaAutoResumeAt: String = "its usage is used up · continues automatically at {time}",
    val reasonQuotaAutoResumeSoon: String = "its usage is used up · continuing automatically soon",
    val reasonQuota: String,
    val reasonAuth: String,
    val reasonAuthFallback: String,
    val reasonAuthApiKey: String,
    val reasonBilling: String,
    val reasonBillingFallback: String,
    val reasonModelConfig: String,
    val reasonInputTooLarge: String,
    val reasonMessageTooLarge: String,
    val reasonModelRefused: String = "blocked by the model's safety check",
    val reasonModelRefusedCyber: String = "blocked by a cybersecurity safety check",
    val reasonModelRefusedBio: String = "blocked by a biosecurity safety check",
    val reasonRuntime: String,
    val durationDays: String,
    val durationHours: String,
    val durationMinutes: String,
    val durationSoon: String,
    val actionRetry: String,
    val actionRetryAriaLabel: String,
    val actionRetrying: String,
    val actionSignIn: String,
    val actionChangeModel: String,
    val actionOpenSettings: String,
    val actionResetSession: String,
    val actionViewLogs: String,
    val othersCanChangeModel: String,
    val othersCanChangeModelAnon: String,
    val othersCanSignIn: String,
    val othersCanSignInAnon: String,
    val othersCanFix: String,
    val othersCanFixAnon: String,
    val othersCanReset: String,
    val othersCanResetAnon: String,
    val othersCanRetry: String,
    val othersCanRetryAnon: String,
    val toastComputerOffline: String,
    val toastRateLimited: String,
)

data class FormattedFailedTurnNotice(
    /** Primary sentence shown in foreground ink. */
    val sentence: String,
    /** Muted "Others" guidance shown after the sentence when viewer cannot take the fix/retry action. */
    val othersHint: String?,
    /** Primary inline action, or null when no action is offered. */
    val action: FailedTurnActionKind?,
    /** Label for [action] (or null when [action] is null). */
    val actionLabel: String?,
    /** Accessible name for the Retry button (`Retry {agent}'s reply`). */
    val retryAriaLabel: String?,
    /** True when manager also gets ` · View logs` beside Retry (`RuntimeError`). */
    val showViewLogs: Boolean,
)

private const val MINUTE_MS: Long = 60_000L
private const val HOUR_MS: Long = 60L * MINUTE_MS
private const val DAY_MS: Long = 24L * HOUR_MS

private val FailedTurnPlaceholder = Regex("""\{(agent|reason|provider|runtime|duration|count|manager|time)\}""")

fun String.substituteFailedTurnTemplate(values: Map<String, String>): String =
    FailedTurnPlaceholder.replace(this) { match -> values[match.groupValues[1]] ?: match.value }

/**
 * Separator between the primary sentence and secondary "Others" hint (slock #17936
 * `failedTurnHintSeparator`): sentences ending with full-width CJK punctuation (`。`, `！`, `？`)
 * take no extra half-width space.
 */
fun failedTurnHintSeparator(sentence: String): String {
    val trimmed = sentence.trimEnd()
    val last = trimmed.lastOrNull()
    return if (last == '。' || last == '！' || last == '？') "" else " "
}

/** Formats remaining time until a known `quota_exhausted` reset (`3h`, `45m`, `2d`, `1m`). */
fun formatFailedTurnResetDuration(
    strings: AgentFailedTurnStrings,
    resetsAtMs: Long,
    nowMs: Long,
): String {
    val remaining = (resetsAtMs - nowMs).coerceAtLeast(0L)
    if (remaining >= DAY_MS) {
        val days = (remaining.toDouble() / DAY_MS.toDouble()).roundToLong().coerceAtLeast(1L)
        return strings.durationDays.substituteFailedTurnTemplate(mapOf("count" to days.toString()))
    }
    if (remaining >= HOUR_MS) {
        val hours = (remaining.toDouble() / HOUR_MS.toDouble()).roundToLong().coerceAtLeast(1L)
        return strings.durationHours.substituteFailedTurnTemplate(mapOf("count" to hours.toString()))
    }
    val minutes = ceil(remaining.toDouble() / MINUTE_MS.toDouble()).toLong()
    if (minutes <= 1L) {
        return strings.durationSoon
    }
    return strings.durationMinutes.substituteFailedTurnTemplate(mapOf("count" to minutes.toString()))
}

private data class FormattedReason(
    val reason: String,
    val quotaFutureReset: Boolean = false,
)

private fun formatReason(
    strings: AgentFailedTurnStrings,
    notice: AgentFailedTurnNotice,
    nowMs: Long,
    autoResumeEnabled: Boolean = false,
    formatClock: (Long) -> String = { formatRaftLocalClock(it, localOffsetMinutes = 0) },
): FormattedReason {
    val provider = notice.providerName?.trim()?.takeIf { it.isNotEmpty() }
    val runtime = notice.runtimeName?.trim()?.takeIf { it.isNotEmpty() }
    return when (notice.failureClass) {
        AgentFailedTurnFailureClass.ProviderConnectionError ->
            FormattedReason(
                reason =
                    if (provider != null) {
                        strings.reasonConnection.substituteFailedTurnTemplate(mapOf("provider" to provider))
                    } else {
                        strings.reasonConnectionFallback
                    },
            )
        AgentFailedTurnFailureClass.ProviderStreamError,
        AgentFailedTurnFailureClass.ProviderServerError ->
            FormattedReason(
                reason =
                    if (provider != null) {
                        strings.reasonProvider.substituteFailedTurnTemplate(mapOf("provider" to provider))
                    } else {
                        strings.reasonProviderFallback
                    },
            )
        AgentFailedTurnFailureClass.TimeoutError ->
            FormattedReason(
                reason =
                    if (provider != null) {
                        strings.reasonTimeout.substituteFailedTurnTemplate(mapOf("provider" to provider))
                    } else {
                        strings.reasonTimeoutFallback
                    },
            )
        AgentFailedTurnFailureClass.RateLimitError ->
            FormattedReason(
                reason =
                    if (provider != null) {
                        strings.reasonRateLimit.substituteFailedTurnTemplate(mapOf("provider" to provider))
                    } else {
                        strings.reasonRateLimitFallback
                    },
            )
        AgentFailedTurnFailureClass.QuotaExhausted -> {
            val resetsAtMs = notice.resetsAt?.let(::parseRaftTimestampEpochMillisOrNull)
            if (autoResumeEnabled && isQuotaAutoResumeEligible(notice) && resetsAtMs != null) {
                if (resetsAtMs > nowMs) {
                    val time = formatClock(resetsAtMs)
                    FormattedReason(
                        reason = strings.reasonQuotaAutoResumeAt.substituteFailedTurnTemplate(mapOf("time" to time)),
                        quotaFutureReset = true,
                    )
                } else {
                    FormattedReason(
                        reason = strings.reasonQuotaAutoResumeSoon,
                        quotaFutureReset = true,
                    )
                }
            } else if (resetsAtMs != null && resetsAtMs > nowMs) {
                val duration = formatFailedTurnResetDuration(strings, resetsAtMs, nowMs)
                FormattedReason(
                    reason = strings.reasonQuotaWithReset.substituteFailedTurnTemplate(mapOf("duration" to duration)),
                    quotaFutureReset = true,
                )
            } else {
                FormattedReason(
                    reason = strings.reasonQuota,
                    quotaFutureReset = false,
                )
            }
        }
        AgentFailedTurnFailureClass.AuthError ->
            if (notice.authKind == AgentFailedTurnAuthKind.ApiKey) {
                FormattedReason(reason = strings.reasonAuthApiKey)
            } else {
                FormattedReason(
                    reason =
                        if (runtime != null) {
                            strings.reasonAuth.substituteFailedTurnTemplate(mapOf("runtime" to runtime))
                        } else {
                            strings.reasonAuthFallback
                        },
                )
            }
        AgentFailedTurnFailureClass.BillingError ->
            FormattedReason(
                reason =
                    if (provider != null) {
                        strings.reasonBilling.substituteFailedTurnTemplate(mapOf("provider" to provider))
                    } else {
                        strings.reasonBillingFallback
                    },
            )
        AgentFailedTurnFailureClass.ModelConfigError ->
            FormattedReason(reason = strings.reasonModelConfig)
        AgentFailedTurnFailureClass.InputTooLargeError ->
            FormattedReason(reason = strings.reasonInputTooLarge)
        AgentFailedTurnFailureClass.MessageTooLargeError ->
            FormattedReason(reason = strings.reasonMessageTooLarge)
        AgentFailedTurnFailureClass.ModelRefusedError ->
            FormattedReason(
                reason =
                    when (notice.refusalCategory) {
                        AgentFailedTurnRefusalCategory.Cyber -> strings.reasonModelRefusedCyber
                        AgentFailedTurnRefusalCategory.Bio -> strings.reasonModelRefusedBio
                        null -> strings.reasonModelRefused
                    },
            )
        AgentFailedTurnFailureClass.RuntimeError,
        AgentFailedTurnFailureClass.ManagerActionRequired,
        AgentFailedTurnFailureClass.Unknown ->
            FormattedReason(reason = strings.reasonRuntime)
    }
}

private fun formatOthersHint(
    notice: AgentFailedTurnNotice,
    namedTemplate: String,
    anonTemplate: String,
): String {
    val manager = notice.managerDisplayName?.trim()?.takeIf { it.isNotEmpty() }
    return if (manager != null) {
        namedTemplate.substituteFailedTurnTemplate(mapOf("manager" to manager))
    } else {
        anonTemplate
    }
}

/**
 * Pure presentation projection matching Failed Turn Notice design artifact v6 + slock #17873 / #17936.
 */
fun formatFailedTurnNotice(
    strings: AgentFailedTurnStrings,
    notice: AgentFailedTurnNotice,
    agentName: String,
    nowMs: Long,
    retrying: Boolean = false,
    allowElapsedQuotaOptimisticRetry: Boolean = false,
    autoResumeEnabled: Boolean = false,
    formatClock: (Long) -> String = { formatRaftLocalClock(it, localOffsetMinutes = 0) },
): FormattedFailedTurnNotice {
    // Outsider collapsed class (guests & cross-server joint-channel viewers on account-sensitive failures).
    if (notice.failureClass == AgentFailedTurnFailureClass.ManagerActionRequired) {
        val template =
            if (notice.partialOutput) strings.outsiderStoppedBeforeFinishing else strings.outsiderCouldntReply
        return FormattedFailedTurnNotice(
            sentence = template.substituteFailedTurnTemplate(mapOf("agent" to agentName)),
            othersHint = null,
            action = null,
            actionLabel = null,
            retryAriaLabel = null,
            showViewLogs = false,
        )
    }

    val (reason, quotaFutureReset) =
        formatReason(
            strings = strings,
            notice = notice,
            nowMs = nowMs,
            autoResumeEnabled = autoResumeEnabled,
            formatClock = formatClock,
        )
    val sentenceTemplate =
        if (notice.partialOutput) strings.stoppedBeforeFinishing else strings.couldntReply
    val sentence =
        sentenceTemplate.substituteFailedTurnTemplate(
            mapOf("agent" to agentName, "reason" to reason),
        )

    if (notice.canRetry && notice.failureClass != AgentFailedTurnFailureClass.ModelRefusedError) {
        return FormattedFailedTurnNotice(
            sentence = sentence,
            othersHint = null,
            action = FailedTurnActionKind.Retry,
            actionLabel = if (retrying) strings.actionRetrying else strings.actionRetry,
            retryAriaLabel = strings.actionRetryAriaLabel.substituteFailedTurnTemplate(mapOf("agent" to agentName)),
            showViewLogs = notice.canManage && notice.failureClass == AgentFailedTurnFailureClass.RuntimeError,
        )
    }

    // Multi-target turn where the failure is retryable, but viewer cannot post in every target.
    if (notice.failureClass.isImmediatelyRetryable) {
        return FormattedFailedTurnNotice(
            sentence = sentence,
            othersHint = formatOthersHint(notice, strings.othersCanRetry, strings.othersCanRetryAnon),
            action = null,
            actionLabel = null,
            retryAriaLabel = null,
            showViewLogs = false,
        )
    }

    // Manager fix actions.
    if (notice.canManage) {
        return when (notice.failureClass) {
            AgentFailedTurnFailureClass.AuthError ->
                if (notice.authKind == AgentFailedTurnAuthKind.ApiKey) {
                    FormattedFailedTurnNotice(
                        sentence = sentence,
                        othersHint = null,
                        action = FailedTurnActionKind.OpenSettings,
                        actionLabel = strings.actionOpenSettings,
                        retryAriaLabel = null,
                        showViewLogs = false,
                    )
                } else {
                    FormattedFailedTurnNotice(
                        sentence = sentence,
                        othersHint = null,
                        action = FailedTurnActionKind.SignIn,
                        actionLabel = strings.actionSignIn,
                        retryAriaLabel = null,
                        showViewLogs = false,
                    )
                }
            AgentFailedTurnFailureClass.QuotaExhausted,
            AgentFailedTurnFailureClass.ModelConfigError ->
                FormattedFailedTurnNotice(
                    sentence = sentence,
                    othersHint = null,
                    action = FailedTurnActionKind.ChangeModel,
                    actionLabel = strings.actionChangeModel,
                    retryAriaLabel = null,
                    showViewLogs = false,
                )
            AgentFailedTurnFailureClass.BillingError ->
                FormattedFailedTurnNotice(
                    sentence = sentence,
                    othersHint = null,
                    action = FailedTurnActionKind.OpenSettings,
                    actionLabel = strings.actionOpenSettings,
                    retryAriaLabel = null,
                    showViewLogs = false,
                )
            AgentFailedTurnFailureClass.InputTooLargeError ->
                FormattedFailedTurnNotice(
                    sentence = sentence,
                    othersHint = null,
                    action = FailedTurnActionKind.ResetSession,
                    actionLabel = strings.actionResetSession,
                    retryAriaLabel = null,
                    showViewLogs = false,
                )
            AgentFailedTurnFailureClass.ModelRefusedError ->
                FormattedFailedTurnNotice(
                    sentence = sentence,
                    othersHint = null,
                    action = FailedTurnActionKind.ViewLogs,
                    actionLabel = strings.actionViewLogs,
                    retryAriaLabel = null,
                    showViewLogs = false,
                )
            else ->
                FormattedFailedTurnNotice(
                    sentence = sentence,
                    othersHint = null,
                    action = null,
                    actionLabel = null,
                    retryAriaLabel = null,
                    showViewLogs = false,
                )
        }
    }

    // Non-manager ("Others") guidance.
    val othersHint =
        when (notice.failureClass) {
            AgentFailedTurnFailureClass.QuotaExhausted ->
                if (quotaFutureReset) {
                    null
                } else {
                    formatOthersHint(notice, strings.othersCanChangeModel, strings.othersCanChangeModelAnon)
                }
            AgentFailedTurnFailureClass.AuthError ->
                if (notice.authKind == AgentFailedTurnAuthKind.ApiKey) {
                    formatOthersHint(notice, strings.othersCanFix, strings.othersCanFixAnon)
                } else {
                    formatOthersHint(notice, strings.othersCanSignIn, strings.othersCanSignInAnon)
                }
            AgentFailedTurnFailureClass.BillingError ->
                formatOthersHint(notice, strings.othersCanFix, strings.othersCanFixAnon)
            AgentFailedTurnFailureClass.ModelConfigError ->
                formatOthersHint(notice, strings.othersCanChangeModel, strings.othersCanChangeModelAnon)
            AgentFailedTurnFailureClass.InputTooLargeError ->
                formatOthersHint(notice, strings.othersCanReset, strings.othersCanResetAnon)
            else -> null
        }

    return FormattedFailedTurnNotice(
        sentence = sentence,
        othersHint = othersHint,
        action = null,
        actionLabel = null,
        retryAriaLabel = null,
        showViewLogs = false,
    )
}

/** Formats the combined summary sentence + optional muted hint using locale-aware spacing. */
fun FormattedFailedTurnNotice.fullSummaryText(): String =
    if (othersHint.isNullOrEmpty()) {
        sentence
    } else {
        "$sentence${failedTurnHintSeparator(sentence)}$othersHint"
    }

/** Formats the clipboard text for the Copy button in the failed-turn detail sheet. */
fun buildFailedTurnCopyText(
    formatted: FormattedFailedTurnNotice,
    rawDetail: String?,
): String {
    val summary = formatted.fullSummaryText()
    val detail = rawDetail?.trim()?.takeIf { it.isNotEmpty() }
    return if (detail != null) "$summary\n\n$detail" else summary
}
