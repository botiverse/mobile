package build.raft.app.data

import build.raft.app.model.AgentFailedTurnAuthKind
import build.raft.app.model.AgentFailedTurnFailureClass
import build.raft.app.model.AgentFailedTurnNotice
import build.raft.app.model.AgentFailedTurnRefusalCategory
import build.raft.app.model.ChannelId
import build.raft.app.model.MemberId
import build.raft.app.model.ServerId
import build.raft.app.model.parseRaftTimestampEpochMillisOrNull
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AgentFailedTurnCopyTest {
    private val enStrings =
        AgentFailedTurnStrings(
            couldntReply = "{agent} couldn't reply: {reason}.",
            stoppedBeforeFinishing = "{agent} stopped before finishing: {reason}.",
            outsiderCouldntReply = "{agent} couldn't reply. Its manager can fix it.",
            outsiderStoppedBeforeFinishing = "{agent} stopped before finishing. Its manager can fix it.",
            multipleTriggerOne = "{count} agent couldn't reply",
            multipleTriggerOther = "{count} agents couldn't reply",
            popoverTitle = "Couldn't reply",
            reasonConnection = "couldn't reach {provider}",
            reasonConnectionFallback = "couldn't reach its AI provider",
            reasonProvider = "{provider} had a problem",
            reasonProviderFallback = "its AI provider had a problem",
            reasonTimeout = "{provider} didn't answer in time",
            reasonTimeoutFallback = "its AI provider didn't answer in time",
            reasonRateLimit = "{provider} is limiting requests",
            reasonRateLimitFallback = "its AI provider is limiting requests",
            reasonQuotaWithReset = "its usage is used up · back in {duration}",
            reasonQuota = "its usage is used up",
            reasonAuth = "it's signed out of {runtime}",
            reasonAuthFallback = "it's signed out",
            reasonAuthApiKey = "its API key was rejected",
            reasonBilling = "its {provider} account has a billing problem",
            reasonBillingFallback = "its account has a billing problem",
            reasonModelConfig = "its model isn't available",
            reasonInputTooLarge = "the conversation is too long for its model",
            reasonMessageTooLarge = "the message is too large for its model",
            reasonRuntime = "something went wrong",
            durationDays = "{count}d",
            durationHours = "{count}h",
            durationMinutes = "{count}m",
            durationSoon = "1m",
            actionRetry = "Retry",
            actionRetryAriaLabel = "Retry {agent}'s reply",
            actionRetrying = "Retrying…",
            actionSignIn = "Sign in",
            actionChangeModel = "Change model",
            actionOpenSettings = "Open settings",
            actionResetSession = "Reset session",
            actionViewLogs = "View logs",
            othersCanChangeModel = "{manager} can change its model.",
            othersCanChangeModelAnon = "Its manager can change its model.",
            othersCanSignIn = "{manager} can sign it in.",
            othersCanSignInAnon = "Its manager can sign it in.",
            othersCanFix = "{manager} can fix it.",
            othersCanFixAnon = "Its manager can fix it.",
            othersCanReset = "{manager} can reset it.",
            othersCanResetAnon = "Its manager can reset it.",
            othersCanRetry = "{manager} can retry it.",
            othersCanRetryAnon = "Its manager can retry it.",
            toastComputerOffline = "{agent}'s computer is offline. Retry once it's back.",
            toastRateLimited = "{agent} was retried several times just now. Try again in a few minutes.",
        )

    private fun notice(
        failureClass: AgentFailedTurnFailureClass,
        partialOutput: Boolean = false,
        canRetry: Boolean = false,
        canManage: Boolean = false,
        resetsAt: String? = null,
        managerDisplayName: String? = null,
        providerName: String? = "Claude",
        runtimeName: String? = "Claude Code",
        authKind: AgentFailedTurnAuthKind? = null,
        refusalCategory: AgentFailedTurnRefusalCategory? = null,
    ) = AgentFailedTurnNotice(
        turnId = "turn-1",
        agentId = MemberId("agent-1"),
        serverId = ServerId("srv-1"),
        channelId = ChannelId("ch-1"),
        parentMessageId = null,
        failureClass = failureClass,
        resetsAt = resetsAt,
        partialOutput = partialOutput,
        canRetry = canRetry,
        canManage = canManage,
        managerDisplayName = managerDisplayName,
        providerName = providerName,
        runtimeName = runtimeName,
        authKind = authKind,
        createdAt = "2026-12-02T10:00:00.000Z",
        refusalCategory = refusalCategory,
    )

    @Test
    fun formatsRetryableAndPartialOutputNotices() {
        val formatted =
            formatFailedTurnNotice(
                strings = enStrings,
                notice = notice(AgentFailedTurnFailureClass.ProviderServerError, partialOutput = true, canRetry = true),
                agentName = "Niko",
                nowMs = 0L,
            )
        assertEquals("Niko stopped before finishing: Claude had a problem.", formatted.sentence)
        assertNull(formatted.othersHint)
        assertEquals(FailedTurnActionKind.Retry, formatted.action)
        assertEquals("Retry", formatted.actionLabel)
        assertEquals("Retry Niko's reply", formatted.retryAriaLabel)
        assertFalse(formatted.showViewLogs)

        val retrying =
            formatFailedTurnNotice(
                strings = enStrings,
                notice = notice(AgentFailedTurnFailureClass.RuntimeError, canRetry = true, canManage = true),
                agentName = "Niko",
                nowMs = 0L,
                retrying = true,
            )
        assertEquals("Retrying…", retrying.actionLabel)
        assertTrue(retrying.showViewLogs)
    }

    @Test
    fun formatsAuthMachineSignInVsApiKeyForManagerAndMember() {
        val managerSignIn =
            formatFailedTurnNotice(
                strings = enStrings,
                notice = notice(AgentFailedTurnFailureClass.AuthError, canManage = true, authKind = AgentFailedTurnAuthKind.MachineSignIn),
                agentName = "Niko",
                nowMs = 0L,
            )
        assertEquals("Niko couldn't reply: it's signed out of Claude Code.", managerSignIn.sentence)
        assertEquals(FailedTurnActionKind.SignIn, managerSignIn.action)
        assertEquals("Sign in", managerSignIn.actionLabel)

        val managerApiKey =
            formatFailedTurnNotice(
                strings = enStrings,
                notice = notice(AgentFailedTurnFailureClass.AuthError, canManage = true, authKind = AgentFailedTurnAuthKind.ApiKey),
                agentName = "Niko",
                nowMs = 0L,
            )
        assertEquals("Niko couldn't reply: its API key was rejected.", managerApiKey.sentence)
        assertEquals(FailedTurnActionKind.OpenSettings, managerApiKey.action)
        assertEquals("Open settings", managerApiKey.actionLabel)

        val memberApiKey =
            formatFailedTurnNotice(
                strings = enStrings,
                notice = notice(
                    AgentFailedTurnFailureClass.AuthError,
                    canManage = false,
                    managerDisplayName = "Alice",
                    authKind = AgentFailedTurnAuthKind.ApiKey,
                ),
                agentName = "Niko",
                nowMs = 0L,
            )
        assertEquals("Alice can fix it.", memberApiKey.othersHint)
        assertNull(memberApiKey.action)
    }

    @Test
    fun formatsQuotaCountdownAndOutsiderCollapseAndMultiTargetOthersHint() {
        val nowMs = parseRaftTimestampEpochMillisOrNull("2026-12-02T10:00:00.000Z")!!
        val quotaFuture =
            formatFailedTurnNotice(
                strings = enStrings,
                notice = notice(
                    AgentFailedTurnFailureClass.QuotaExhausted,
                    resetsAt = "2026-12-02T13:00:00.000Z",
                    canManage = false,
                    managerDisplayName = "Alice",
                ),
                agentName = "Niko",
                nowMs = nowMs,
            )
        assertEquals("Niko couldn't reply: its usage is used up · back in 3h.", quotaFuture.sentence)
        assertNull(quotaFuture.othersHint)

        val outsider =
            formatFailedTurnNotice(
                strings = enStrings,
                notice = notice(AgentFailedTurnFailureClass.ManagerActionRequired, partialOutput = false),
                agentName = "Niko",
                nowMs = nowMs,
            )
        assertEquals("Niko couldn't reply. Its manager can fix it.", outsider.sentence)
        assertNull(outsider.action)
        assertNull(outsider.othersHint)

        val multiTargetMember =
            formatFailedTurnNotice(
                strings = enStrings,
                notice = notice(
                    AgentFailedTurnFailureClass.TimeoutError,
                    canRetry = false,
                    canManage = false,
                    managerDisplayName = "Alice",
                ),
                agentName = "Niko",
                nowMs = nowMs,
            )
        assertEquals("Alice can retry it.", multiTargetMember.othersHint)
        assertNull(multiTargetMember.action)

        val messageTooLarge =
            formatFailedTurnNotice(
                strings = enStrings,
                notice = notice(AgentFailedTurnFailureClass.MessageTooLargeError, canManage = true),
                agentName = "Niko",
                nowMs = nowMs,
            )
        assertEquals("Niko couldn't reply: the message is too large for its model.", messageTooLarge.sentence)
        assertNull(messageTooLarge.action)
        assertNull(messageTooLarge.othersHint)
    }

    @Test
    fun hintSeparatorRespectsCjkPunctuationAndBuildsCopyPayload() {
        assertEquals(" ", failedTurnHintSeparator("Niko couldn't reply: something went wrong."))
        assertEquals("", failedTurnHintSeparator("Niko 没能回复：出了点问题。"))
        assertEquals("", failedTurnHintSeparator("Niko 没能回复！"))
        assertEquals("", failedTurnHintSeparator("Niko 没能回复？"))

        val formatted =
            formatFailedTurnNotice(
                strings = enStrings,
                notice = notice(AgentFailedTurnFailureClass.RuntimeError, canRetry = true, canManage = true),
                agentName = "Niko",
                nowMs = 0L,
            )
        assertEquals(
            "Niko couldn't reply: something went wrong.",
            buildFailedTurnCopyText(formatted, null),
        )
        assertEquals(
            "Niko couldn't reply: something went wrong.\n\nHTTP 502 Bad Gateway",
            buildFailedTurnCopyText(formatted, "  HTTP 502 Bad Gateway  "),
        )
    }

    @Test
    fun quotaAutoResumeCopyRespectsFlag24hTtlSoonTransitionAndManualRetry() {
        val nowMs = parseRaftTimestampEpochMillisOrNull("2026-12-02T10:00:00.000Z")!!
        val fixedClock: (Long) -> String = { "13:00" }

        // Eligible within 24h TTL: future resetsAt shows "continues automatically at HH:MM" with no othersHint or action.
        val eligibleFuture =
            notice(
                failureClass = AgentFailedTurnFailureClass.QuotaExhausted,
                resetsAt = "2026-12-02T13:00:00.000Z",
                canRetry = false,
                canManage = false,
                managerDisplayName = "Alice",
            )
        val enAuto =
            formatFailedTurnNotice(
                strings = enStrings,
                notice = eligibleFuture,
                agentName = "Niko",
                nowMs = nowMs,
                autoResumeEnabled = true,
                formatClock = fixedClock,
            )
        assertEquals("Niko couldn't reply: its usage is used up · continues automatically at 13:00.", enAuto.sentence)
        assertNull(enAuto.othersHint)
        assertNull(enAuto.action)

        // Past resetsAt while server holds the row and grants canRetry = true: shows "continuing automatically soon" + Retry.
        val pastResetMs = parseRaftTimestampEpochMillisOrNull("2026-12-02T13:00:05.000Z")!!
        val eligibleElapsed =
            eligibleFuture.copy(
                canRetry = true,
                canManage = true,
            )
        val enElapsed =
            formatFailedTurnNotice(
                strings = enStrings,
                notice = eligibleElapsed,
                agentName = "Niko",
                nowMs = pastResetMs,
                autoResumeEnabled = true,
                formatClock = fixedClock,
            )
        assertEquals("Niko couldn't reply: its usage is used up · continuing automatically soon.", enElapsed.sentence)
        assertEquals(FailedTurnActionKind.Retry, enElapsed.action)
        assertEquals("Retry", enElapsed.actionLabel)

        // Weekly limit (>24h TTL): must NEVER promise automatic resume even when flag is ON.
        val weekly =
            notice(
                failureClass = AgentFailedTurnFailureClass.QuotaExhausted,
                resetsAt = "2026-12-05T10:00:00.000Z",
                canRetry = false,
                canManage = false,
            )
        val weeklyFormatted =
            formatFailedTurnNotice(
                strings = enStrings,
                notice = weekly,
                agentName = "Niko",
                nowMs = nowMs,
                autoResumeEnabled = true,
                formatClock = fixedClock,
            )
        assertEquals("Niko couldn't reply: its usage is used up · back in 3d.", weeklyFormatted.sentence)
        assertNull(weeklyFormatted.action)

        // Manager cleared blocker early (server nulls resetsAt, sets canRetry = true): plain quota copy + Retry.
        val clearedEarly =
            notice(
                failureClass = AgentFailedTurnFailureClass.QuotaExhausted,
                resetsAt = null,
                canRetry = true,
                canManage = true,
            )
        val clearedFormatted =
            formatFailedTurnNotice(
                strings = enStrings,
                notice = clearedEarly,
                agentName = "Niko",
                nowMs = nowMs,
                autoResumeEnabled = true,
                formatClock = fixedClock,
            )
        assertEquals("Niko couldn't reply: its usage is used up.", clearedFormatted.sentence)
        assertEquals(FailedTurnActionKind.Retry, clearedFormatted.action)
    }

    @Test
    fun formatsModelRefusedErrorAndUnknownFallbackNotices() {
        val managerGeneral =
            formatFailedTurnNotice(
                strings = enStrings,
                notice =
                    notice(
                        failureClass = AgentFailedTurnFailureClass.ModelRefusedError,
                        canRetry = true, // guarded even if server erroneously sent true
                        canManage = true,
                    ),
                agentName = "Niko",
                nowMs = 0L,
            )
        assertEquals("Niko couldn't reply: blocked by the model's safety check.", managerGeneral.sentence)
        assertEquals(FailedTurnActionKind.ViewLogs, managerGeneral.action)
        assertEquals("View logs", managerGeneral.actionLabel)
        assertFalse(managerGeneral.showViewLogs)
        assertNull(managerGeneral.othersHint)

        val memberCyber =
            formatFailedTurnNotice(
                strings = enStrings,
                notice =
                    notice(
                        failureClass = AgentFailedTurnFailureClass.ModelRefusedError,
                        refusalCategory = AgentFailedTurnRefusalCategory.Cyber,
                        partialOutput = true,
                        canRetry = false,
                        canManage = false,
                        managerDisplayName = "Alice",
                    ),
                agentName = "Niko",
                nowMs = 0L,
            )
        assertEquals("Niko stopped before finishing: blocked by a cybersecurity safety check.", memberCyber.sentence)
        assertNull(memberCyber.action)
        assertNull(memberCyber.actionLabel)
        assertFalse(memberCyber.showViewLogs)
        assertNull(memberCyber.othersHint)

        val bioRefused =
            formatFailedTurnNotice(
                strings = enStrings,
                notice =
                    notice(
                        failureClass = AgentFailedTurnFailureClass.ModelRefusedError,
                        refusalCategory = AgentFailedTurnRefusalCategory.Bio,
                        canManage = false,
                    ),
                agentName = "Niko",
                nowMs = 0L,
            )
        assertEquals("Niko couldn't reply: blocked by a biosecurity safety check.", bioRefused.sentence)
        assertNull(bioRefused.action)

        val unknownFallback =
            formatFailedTurnNotice(
                strings = enStrings,
                notice =
                    notice(
                        failureClass = AgentFailedTurnFailureClass.Unknown,
                        canRetry = false,
                        canManage = false,
                    ),
                agentName = "Niko",
                nowMs = 0L,
            )
        assertEquals("Niko couldn't reply: something went wrong.", unknownFallback.sentence)
        assertNull(unknownFallback.action)
    }
}
