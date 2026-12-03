@file:OptIn(build.raft.app.RaftCoreInternalApi::class)

package build.raft.app.data

import kotlinx.coroutines.flow.MutableStateFlow

/**
 * The production account binding transition ([processAccountBindingTransition]) with the
 * pending-send journal's lifecycle wired in (RFC v9 §6.3 Guardrail 4):
 * - Sign-out (unchecked "Also clear local data") preserves pending sends in MMKV `slockPendingOutbox`
 *   marked `awaiting_relogin_confirmation` rather than deleting them, so they survive sign-out
 *   and are NEVER auto-sent on re-login.
 * - Same-account re-login detects preserved outbox entries and notifies [onPreservedOutboxDetected]
 *   so the UI prompts the user to explicitly Send or Discard them.
 */
internal fun processAccountBindingTransitionWithPendingSends(
    presenceAuthContext: MutableStateFlow<ProcessPresenceAuthContext?>,
    accountBinding: MutableStateFlow<RaftAccountBinding<ProcessPresenceAuthContext>>,
    registry: ProcessMemberPresenceRegistry,
    journal: ThreadPendingSendJournal,
    currentEnvironmentId: () -> String,
    diagnosticsLogger: (String) -> Unit,
    onPreservedOutboxDetected: ((environmentId: String, principalId: String, authGeneration: Long, entries: List<PreservedOutboxEntrySummary>) -> Unit)? = null,
    onBindingRetiredExtra: ((ProcessPresenceAuthContext) -> Unit)? = null,
): (RealtimeAuthRevision, RaftAuthSessionState) -> Unit =
    processAccountBindingTransition(
        presenceAuthContext = presenceAuthContext,
        accountBinding = accountBinding,
        registry = registry,
        currentEnvironmentId = currentEnvironmentId,
        // RFC v9 §6.3 Guardrail 4: preserve pending sends across sign-out in MMKV `slockPendingOutbox`
        // marked `awaiting_relogin_confirmation` so they are never silently auto-sent upon re-login.
        // (When the user explicitly checked "Also clear local data" at sign-out, AccountLocalData
        // already wiped this account's MMKV outbox partition before authDataSource.logout().)
        onBindingRetired = { retired ->
            val preserved = journal.preserveForSignOut(
                environmentId = retired.environmentId,
                principalId = retired.accountId,
                authGeneration = retired.authorityGeneration,
            )
            diagnosticsLogger(
                "thread_pending_send_signout_preserved " +
                    "environmentId=${retired.environmentId} " +
                    "principalId=${retired.accountId} " +
                    "authGeneration=${retired.authorityGeneration} " +
                    "preserved=$preserved"
            )
            onBindingRetiredExtra?.invoke(retired)
        },
        // RFC v9 §6.3 Guardrail 4: on sign-in / same-account re-login, NEVER auto-send preserved
        // outbox entries from an older auth revision; detect them and notify the UI prompt so the
        // user can explicitly choose Send or Discard.
        onBindingBound = { bound ->
            val preserved = journal.listPreservedForReLogin(
                environmentId = bound.environmentId,
                principalId = bound.accountId,
                currentAuthGeneration = bound.authorityGeneration,
            )
            if (preserved.isNotEmpty()) {
                diagnosticsLogger(
                    "thread_pending_send_relogin_prompt_pending " +
                        "environmentId=${bound.environmentId} " +
                        "principalId=${bound.accountId} " +
                        "authGeneration=${bound.authorityGeneration} " +
                        "count=${preserved.size}"
                )
                onPreservedOutboxDetected?.invoke(
                    bound.environmentId,
                    bound.accountId,
                    bound.authorityGeneration,
                    preserved,
                )
            }
        },
        // Signing in after a cold start that could not read the stored session (architecture
        // review B): the unreadable session's account is unknown, so the same account keeps its
        // sends (moved into this generation); another account's rows go, as on an account switch.
        onBindingBoundAfterUnreadableSession = { bound ->
            val rehomed = journal.recoverAfterUnreadableSession(
                environmentId = bound.environmentId,
                principalId = bound.accountId,
                authGeneration = bound.authorityGeneration,
            )
            diagnosticsLogger(
                "thread_pending_send_unreadable_session_recovered " +
                    "environmentId=${bound.environmentId} " +
                    "principalId=${bound.accountId} " +
                    "authGeneration=${bound.authorityGeneration} " +
                    "rehomed=$rehomed"
            )
        },
        // Same-binding token rotation (401 -> silent refresh): rehome the principal's active
        // journaled pending sends into the successor auth revision.
        onBindingAuthRevisionRotated = { retired, bound ->
            val rehomed = journal.rehomeAuthRevision(
                environmentId = retired.environmentId,
                principalId = retired.accountId,
                fromAuthGeneration = retired.authorityGeneration,
                toAuthGeneration = bound.authorityGeneration,
            )
            diagnosticsLogger(
                "thread_pending_send_auth_revision_rehomed " +
                    "environmentId=${retired.environmentId} " +
                    "principalId=${retired.accountId} " +
                    "fromAuthGeneration=${retired.authorityGeneration} " +
                    "toAuthGeneration=${bound.authorityGeneration} " +
                    "rehomed=$rehomed"
            )
        },
    )
