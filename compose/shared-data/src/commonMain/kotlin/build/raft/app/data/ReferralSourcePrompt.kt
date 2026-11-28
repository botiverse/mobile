package build.raft.app.data

import build.raft.app.RaftCoreInternalApi
import kotlin.time.Clock
import kotlin.time.Instant
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

// Post-onboarding "How did you hear about Raft?" prompt (`referral_source_prompt_v0`, Parity #21a).
// Authoritative contract at botiverse/slock `packages/server/src/routes/auth.ts`,
// `packages/shared/src/index.ts` (`REFERRAL_SOURCES`), and
// `packages/web/src/components/onboarding/referralSourcePromptRule.ts`:
//
//   GET   /api/auth/me   -> { id, referralSource, referralSourceOther, referralSourceSkippedAt, profileSetupCompletedAt }
//   PATCH /api/auth/me   -> { referralSource, referralSourceOther? } or { referralSourceSkipped: true }

@OptIn(ExperimentalSerializationApi::class)
private val referralSourcePromptJson = Json {
    ignoreUnknownKeys = true
    explicitNulls = false
}

const val REFERRAL_SOURCE_OTHER_MAX_LENGTH: Int = 200
const val REFERRAL_SOURCE_NEW_ACCOUNT_WINDOW_MS: Long = 30L * 24 * 60 * 60 * 1000

/** Canonical wire option order matching web `REFERRAL_SOURCES`. */
enum class ReferralSourceOption(val wireValue: String) {
    TwitterX("twitter_x"),
    LinkedIn("linkedin"),
    FriendColleague("friend_colleague"),
    Search("search"),
    HnReddit("hn_reddit"),
    PodcastBlogNewsletter("podcast_blog_newsletter"),
    Other("other");

    companion object {
        fun fromWireValue(value: String?): ReferralSourceOption? {
            val normalized = value?.trim()?.lowercase() ?: return null
            return entries.firstOrNull { it.wireValue == normalized }
        }
    }
}

@Serializable
@RaftCoreInternalApi
data class ReferralSourcePromptAccountDto(
    val id: String,
    val referralSource: String? = null,
    val referralSourceOther: String? = null,
    val referralSourceSkippedAt: String? = null,
    val profileSetupCompletedAt: String? = null,
)

@Serializable
@RaftCoreInternalApi
data class ReferralSourceAnswerBody(
    val referralSource: String,
    val referralSourceOther: String? = null,
)

@OptIn(ExperimentalSerializationApi::class)
@Serializable
@RaftCoreInternalApi
data class ReferralSourceSkipBody(
    @EncodeDefault(EncodeDefault.Mode.ALWAYS)
    val referralSourceSkipped: Boolean = true,
)

@RaftCoreInternalApi
fun buildSharedReferralSourceSubmitBody(
    source: ReferralSourceOption,
    otherText: String? = null,
): String {
    val cleanOther =
        if (source == ReferralSourceOption.Other) {
            otherText?.trim()?.take(REFERRAL_SOURCE_OTHER_MAX_LENGTH)?.takeIf(String::isNotEmpty)
        } else {
            null
        }
    return referralSourcePromptJson.encodeToString(
        ReferralSourceAnswerBody.serializer(),
        ReferralSourceAnswerBody(
            referralSource = source.wireValue,
            referralSourceOther = cleanOther,
        ),
    )
}

@RaftCoreInternalApi
fun buildSharedReferralSourceSkipBody(): String =
    referralSourcePromptJson.encodeToString(
        ReferralSourceSkipBody.serializer(),
        ReferralSourceSkipBody(referralSourceSkipped = true),
    )

data class ReferralSourcePromptAccount(
    val id: String,
    val referralSource: String? = null,
    val referralSourceOther: String? = null,
    val referralSourceSkippedAt: String? = null,
    val profileSetupCompletedAt: String? = null,
) {
    val answeredOrSkipped: Boolean
        get() = !referralSource.isNullOrBlank() || !referralSourceSkippedAt.isNullOrBlank()
}

@RaftCoreInternalApi
fun parseSharedReferralSourceAccount(
    statusCode: Int,
    bodyText: String?,
    traceId: String? = null,
): DataResult<ReferralSourcePromptAccount> {
    if (statusCode !in 200..299) {
        val envelope = if (statusCode > 0) parseHttpErrorEnvelope(bodyText) else null
        return DataResult.Error(
            ScreenError(
                code = "referral_source_prompt_http_$statusCode",
                retryable = statusCode >= 500,
                serverMessage = envelope?.serverMessage,
                serverCode = envelope?.serverCode,
                traceId = traceId,
            )
        )
    }
    val dto =
        bodyText?.takeIf { it.isNotBlank() }?.let { body ->
            runCatching {
                referralSourcePromptJson.decodeFromString(ReferralSourcePromptAccountDto.serializer(), body)
            }.getOrNull()
        } ?: return DataResult.Error(
            ScreenError(
                code = "referral_source_prompt_contract_mismatch",
                retryable = false,
                traceId = traceId,
            )
        )
    return DataResult.Content(
        ReferralSourcePromptAccount(
            id = dto.id,
            referralSource = dto.referralSource?.trim()?.takeIf(String::isNotEmpty),
            referralSourceOther = dto.referralSourceOther?.trim()?.takeIf(String::isNotEmpty),
            referralSourceSkippedAt = dto.referralSourceSkippedAt?.trim()?.takeIf(String::isNotEmpty),
            profileSetupCompletedAt = dto.profileSetupCompletedAt?.trim()?.takeIf(String::isNotEmpty),
        )
    )
}

/**
 * Pure check matching web `isNewAccount` (`referralSourcePromptRule.ts`):
 * only accounts whose `profileSetupCompletedAt` is a valid ISO-8601 timestamp within the last
 * 30 days are eligible (`null`, `"legacy_complete"`, or unparseable timestamps return `false`).
 */
fun isNewReferralPromptAccount(
    profileSetupCompletedAt: String?,
    nowMs: Long,
): Boolean {
    val trimmed = profileSetupCompletedAt?.trim()?.takeIf(String::isNotEmpty) ?: return false
    val completedMs = runCatching { Instant.parse(trimmed).toEpochMilliseconds() }.getOrNull() ?: return false
    return nowMs - completedMs <= REFERRAL_SOURCE_NEW_ACCOUNT_WINDOW_MS
}

data class ReferralSourcePromptGatingFacts(
    val flagEnabled: Boolean,
    val account: ReferralSourcePromptAccount?,
    val nowMs: Long,
    val serverRole: String?,
    val setupAdmissionAllowsHome: Boolean,
    val sawServerSetupThisSession: Boolean,
    val minBuildGateBlocking: Boolean,
    val announcementBlocking: Boolean,
    val userDialogActive: Boolean,
    val onSettingsSurface: Boolean,
    val pageVisibleAndActive: Boolean,
    val dismissedForUserId: String?,
)

/** Pure visibility predicate mirroring web `shouldShowReferralSourcePrompt`. */
fun shouldShowReferralSourcePrompt(facts: ReferralSourcePromptGatingFacts): Boolean {
    if (!facts.flagEnabled) return false
    val account = facts.account ?: return false
    if (account.answeredOrSkipped) return false
    if (facts.dismissedForUserId == account.id) return false
    if (!isNewReferralPromptAccount(account.profileSetupCompletedAt, facts.nowMs)) return false
    val role = facts.serverRole?.trim()?.takeIf(String::isNotEmpty) ?: return false
    if (role.equals("guest", ignoreCase = true)) return false
    if (!facts.setupAdmissionAllowsHome || facts.sawServerSetupThisSession) return false
    if (facts.minBuildGateBlocking || facts.announcementBlocking || facts.userDialogActive) return false
    if (facts.onSettingsSurface || !facts.pageVisibleAndActive) return false
    return true
}

@RaftCoreInternalApi
interface ReferralSourcePromptDataSource {
    suspend fun readAccount(): DataResult<ReferralSourcePromptAccount>
    suspend fun submitAnswer(source: ReferralSourceOption, otherText: String?): DataResult<ReferralSourcePromptAccount>
    suspend fun skip(): DataResult<ReferralSourcePromptAccount>
}

@RaftCoreInternalApi
class NetworkReferralSourcePromptDataSource(
    private val networkClient: RaftNetworkClient,
) : ReferralSourcePromptDataSource {
    override suspend fun readAccount(): DataResult<ReferralSourcePromptAccount> =
        networkCall { networkClient.settingsAccount(DataRequestPriority.Background) }

    override suspend fun submitAnswer(
        source: ReferralSourceOption,
        otherText: String?,
    ): DataResult<ReferralSourcePromptAccount> =
        networkCall {
            networkClient.updateSettingsAccount(
                DataRequestPriority.Foreground,
                buildSharedReferralSourceSubmitBody(source, otherText),
            )
        }

    override suspend fun skip(): DataResult<ReferralSourcePromptAccount> =
        networkCall {
            networkClient.updateSettingsAccount(
                DataRequestPriority.Foreground,
                buildSharedReferralSourceSkipBody(),
            )
        }

    private suspend fun networkCall(call: suspend () -> HomeNetworkResponse): DataResult<ReferralSourcePromptAccount> =
        try {
            val response = call()
            parseSharedReferralSourceAccount(
                statusCode = response.code,
                bodyText =
                    if (response.isSuccessful) {
                        response.bodyText
                    } else {
                        response.errorBodyText?.takeIf { it.isNotBlank() } ?: response.bodyText
                    },
                traceId = response.traceId,
            )
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Throwable) {
            DataResult.Error(ScreenError(code = "network_unavailable", retryable = true, traceId = null))
        }
}

enum class ReferralSourcePromptAction {
    Submitting,
    Skipping,
}

data class ReferralSourcePromptState(
    val accountId: String? = null,
    val account: ReferralSourcePromptAccount? = null,
    val loaded: Boolean = false,
    val activeAction: ReferralSourcePromptAction? = null,
    val saveFailure: ScreenError? = null,
    /** Process-memory session dismissal ("Not now" / Close / Escape), never persisted to disk/server. */
    val dismissedForUserId: String? = null,
    /** Server IDs that entered `ServerSetupAdmissionState.Blocked` during this process. */
    val sawServerSetupIds: Set<String> = emptySet(),
) {
    val saving: Boolean get() = activeAction != null
}

/**
 * Process-scoped store for `referral_source_prompt_v0` (follows [SharedAssistantOtterPrefsStore]):
 * - Lazy single-flight `GET /api/auth/me` ONLY when `referral_source_prompt_v0` is ON for the
 *   active server (zero network calls while the flag is OFF).
 * - Session-only dismissal kept strictly in process memory per userId.
 * - `PATCH /api/auth/me` for submit & skip; failure keeps the card open with an inline warning.
 */
class SharedReferralSourcePromptStore @RaftCoreInternalApi constructor(
    private val dataSource: ReferralSourcePromptDataSource,
    private val scope: CoroutineScope,
    private val logger: (String) -> Unit = {},
    private val nowMillis: () -> Long = { Clock.System.now().toEpochMilliseconds() },
) {
    private val mutableState = MutableStateFlow(ReferralSourcePromptState())
    val state: StateFlow<ReferralSourcePromptState> = mutableState.asStateFlow()

    private val lock = SynchronizedObject()
    private var readJob: Job? = null
    private var mutationJob: Job? = null
    private var sessionGeneration: Long = 0L

    fun currentNowMs(): Long = nowMillis()

    fun noteServerSetupBlocked(serverId: String?) {
        val clean = serverId?.trim()?.takeIf(String::isNotEmpty) ?: return
        mutableState.update { current ->
            if (clean in current.sawServerSetupIds) current else current.copy(sawServerSetupIds = current.sawServerSetupIds + clean)
        }
    }

    fun clearSaveFailure() {
        mutableState.update { current ->
            if (current.saveFailure == null) current else current.copy(saveFailure = null)
        }
    }

    fun ensureLoaded(accountId: String) {
        val account = accountId.trim().takeIf(String::isNotEmpty) ?: return
        val job =
            synchronized(lock) {
                val current = mutableState.value
                if (current.accountId != account) {
                    sessionGeneration += 1L
                    readJob?.cancel()
                    readJob = null
                    mutationJob?.cancel()
                    mutationJob = null
                    mutableState.value =
                        ReferralSourcePromptState(
                            accountId = account,
                            dismissedForUserId = current.dismissedForUserId.takeIf { it == account },
                            sawServerSetupIds = current.sawServerSetupIds,
                        )
                } else if (current.loaded || readJob?.isActive == true) {
                    return
                }
                val gen = sessionGeneration
                scope.launch(start = CoroutineStart.LAZY) {
                    val result = dataSource.readAccount()
                    synchronized(lock) {
                        if (sessionGeneration != gen) return@synchronized
                        mutableState.update { now ->
                            if (now.accountId != account || now.loaded) {
                                now
                            } else {
                                when (result) {
                                    is DataResult.Content ->
                                        now.copy(account = result.data, loaded = true)
                                    else -> {
                                        logger("referral_source_prompt read_failed")
                                        // Fail-closed: do not prompt if live /auth/me failed, and do not spin-retry.
                                        now.copy(account = null, loaded = true)
                                    }
                                }
                            }
                        }
                    }
                }.also { readJob = it }
            }
        job.start()
    }

    fun dismissForSession(accountId: String) {
        val account = accountId.trim().takeIf(String::isNotEmpty) ?: return
        mutableState.update { now ->
            now.copy(dismissedForUserId = account, saveFailure = null)
        }
    }

    fun submit(accountId: String, source: ReferralSourceOption, otherText: String?) {
        val account = accountId.trim().takeIf(String::isNotEmpty) ?: return
        val job =
            synchronized(lock) {
                val current = mutableState.value
                if (current.accountId != account || current.saving) {
                    return
                }
                readJob?.cancel()
                readJob = null
                val gen = sessionGeneration
                mutableState.value =
                    current.copy(
                        activeAction = ReferralSourcePromptAction.Submitting,
                        saveFailure = null,
                    )
                scope.launch(start = CoroutineStart.LAZY) {
                    val result = dataSource.submitAnswer(source, otherText)
                    synchronized(lock) {
                        if (sessionGeneration != gen) return@synchronized
                        mutableState.update { now ->
                            if (now.accountId != account) return@update now
                            when (result) {
                                is DataResult.Content ->
                                    now.copy(
                                        account = result.data,
                                        loaded = true,
                                        activeAction = null,
                                        saveFailure = null,
                                    )
                                is DataResult.Error ->
                                    now.copy(
                                        activeAction = null,
                                        saveFailure = result.error,
                                    )
                                else ->
                                    now.copy(
                                        activeAction = null,
                                        saveFailure = ScreenError(code = "referral_source_prompt_save_failed", traceId = null),
                                    )
                            }
                        }
                    }
                }.also { mutationJob = it }
            }
        logger("referral_source_prompt submit_start source=${source.wireValue}")
        job.start()
    }

    fun skip(accountId: String) {
        val account = accountId.trim().takeIf(String::isNotEmpty) ?: return
        val job =
            synchronized(lock) {
                val current = mutableState.value
                if (current.accountId != account || current.saving) {
                    return
                }
                readJob?.cancel()
                readJob = null
                val gen = sessionGeneration
                mutableState.value =
                    current.copy(
                        activeAction = ReferralSourcePromptAction.Skipping,
                        saveFailure = null,
                    )
                scope.launch(start = CoroutineStart.LAZY) {
                    val result = dataSource.skip()
                    synchronized(lock) {
                        if (sessionGeneration != gen) return@synchronized
                        mutableState.update { now ->
                            if (now.accountId != account) return@update now
                            when (result) {
                                is DataResult.Content ->
                                    now.copy(
                                        account = result.data,
                                        loaded = true,
                                        activeAction = null,
                                        saveFailure = null,
                                    )
                                is DataResult.Error ->
                                    now.copy(
                                        activeAction = null,
                                        saveFailure = result.error,
                                    )
                                else ->
                                    now.copy(
                                        activeAction = null,
                                        saveFailure = ScreenError(code = "referral_source_prompt_save_failed", traceId = null),
                                    )
                            }
                        }
                    }
                }.also { mutationJob = it }
            }
        logger("referral_source_prompt skip_start")
        job.start()
    }

    fun resetOnSignOut() {
        synchronized(lock) {
            sessionGeneration += 1L
            readJob?.cancel()
            readJob = null
            mutationJob?.cancel()
            mutationJob = null
            mutableState.value = ReferralSourcePromptState()
        }
    }
}
