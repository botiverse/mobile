package build.raft.app.data

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class ReferralSourcePromptTest {
    private val nowMs = 1_795_824_000_000L // 2026-11-28T00:00:00Z

    private class FakeReferralDataSource(
        var readResult: DataResult<ReferralSourcePromptAccount> =
            DataResult.Content(
                ReferralSourcePromptAccount(
                    id = "user-1",
                    profileSetupCompletedAt = "2026-11-20T00:00:00Z",
                )
            ),
        var submitResult: DataResult<ReferralSourcePromptAccount> =
            DataResult.Content(
                ReferralSourcePromptAccount(
                    id = "user-1",
                    referralSource = "twitter_x",
                    profileSetupCompletedAt = "2026-11-20T00:00:00Z",
                )
            ),
        var skipResult: DataResult<ReferralSourcePromptAccount> =
            DataResult.Content(
                ReferralSourcePromptAccount(
                    id = "user-1",
                    referralSourceSkippedAt = "2026-11-28T00:00:00Z",
                    profileSetupCompletedAt = "2026-11-20T00:00:00Z",
                )
            ),
    ) : ReferralSourcePromptDataSource {
        var readCount = 0
        val submitted = mutableListOf<Pair<ReferralSourceOption, String?>>()
        var skipCount = 0

        override suspend fun readAccount(): DataResult<ReferralSourcePromptAccount> {
            readCount++
            return readResult
        }

        override suspend fun submitAnswer(
            source: ReferralSourceOption,
            otherText: String?,
        ): DataResult<ReferralSourcePromptAccount> {
            submitted += source to otherText
            return submitResult
        }

        override suspend fun skip(): DataResult<ReferralSourcePromptAccount> {
            skipCount++
            return skipResult
        }
    }

    @Test
    fun wireOptionOrderAndPayloadEncodingMatchWebContract() {
        assertEquals(
            listOf(
                "twitter_x",
                "linkedin",
                "friend_colleague",
                "search",
                "hn_reddit",
                "podcast_blog_newsletter",
                "other",
            ),
            ReferralSourceOption.entries.map { it.wireValue },
        )

        assertEquals(
            """{"referralSource":"twitter_x"}""",
            buildSharedReferralSourceSubmitBody(ReferralSourceOption.TwitterX, "ignored"),
        )
        assertEquals(
            """{"referralSource":"other"}""",
            buildSharedReferralSourceSubmitBody(ReferralSourceOption.Other, "   "),
        )
        assertEquals(
            """{"referralSource":"other","referralSourceOther":"Vancouver meetup"}""",
            buildSharedReferralSourceSubmitBody(ReferralSourceOption.Other, "  Vancouver meetup  "),
        )
        val longOther = "x".repeat(250)
        val clamped = buildSharedReferralSourceSubmitBody(ReferralSourceOption.Other, longOther)
        assertTrue(clamped.contains(""""referralSourceOther":"${"x".repeat(200)}""""))
        assertEquals("""{"referralSourceSkipped":true}""", buildSharedReferralSourceSkipBody())
    }

    @Test
    fun newAccountWindowRejectsLegacyMissingAndExpiredTimestamps() {
        assertTrue(isNewReferralPromptAccount("2026-11-20T00:00:00Z", nowMs))
        assertTrue(isNewReferralPromptAccount("2026-10-29T00:00:00Z", nowMs))
        assertFalse(isNewReferralPromptAccount("2026-10-28T23:59:59Z", nowMs))
        assertFalse(isNewReferralPromptAccount("legacy_complete", nowMs))
        assertFalse(isNewReferralPromptAccount(null, nowMs))
        assertFalse(isNewReferralPromptAccount("not-a-date", nowMs))
    }

    @Test
    fun gatingRuleMatchesWebSuppressionMatrix() {
        val base =
            ReferralSourcePromptGatingFacts(
                flagEnabled = true,
                account =
                    ReferralSourcePromptAccount(
                        id = "user-1",
                        profileSetupCompletedAt = "2026-11-20T00:00:00Z",
                    ),
                nowMs = nowMs,
                serverRole = "member",
                setupAdmissionAllowsHome = true,
                sawServerSetupThisSession = false,
                minBuildGateBlocking = false,
                announcementBlocking = false,
                userDialogActive = false,
                onSettingsSurface = false,
                pageVisibleAndActive = true,
                dismissedForUserId = null,
            )
        assertTrue(shouldShowReferralSourcePrompt(base))
        assertFalse(shouldShowReferralSourcePrompt(base.copy(flagEnabled = false)))
        assertFalse(shouldShowReferralSourcePrompt(base.copy(account = null)))
        assertFalse(shouldShowReferralSourcePrompt(base.copy(account = base.account!!.copy(referralSource = "search"))))
        assertFalse(shouldShowReferralSourcePrompt(base.copy(account = base.account!!.copy(referralSourceSkippedAt = "2026-11-25T00:00:00Z"))))
        assertFalse(shouldShowReferralSourcePrompt(base.copy(serverRole = "guest")))
        assertFalse(shouldShowReferralSourcePrompt(base.copy(serverRole = null)))
        assertFalse(shouldShowReferralSourcePrompt(base.copy(setupAdmissionAllowsHome = false)))
        assertFalse(shouldShowReferralSourcePrompt(base.copy(sawServerSetupThisSession = true)))
        assertFalse(shouldShowReferralSourcePrompt(base.copy(minBuildGateBlocking = true)))
        assertFalse(shouldShowReferralSourcePrompt(base.copy(announcementBlocking = true)))
        assertFalse(shouldShowReferralSourcePrompt(base.copy(userDialogActive = true)))
        assertFalse(shouldShowReferralSourcePrompt(base.copy(onSettingsSurface = true)))
        assertFalse(shouldShowReferralSourcePrompt(base.copy(pageVisibleAndActive = false)))
        assertFalse(shouldShowReferralSourcePrompt(base.copy(dismissedForUserId = "user-1")))
        assertTrue(shouldShowReferralSourcePrompt(base.copy(dismissedForUserId = "other-user")))
    }

    @Test
    fun storeLoadsOnceHandlesSubmitFailureRecoveryAndSessionDismissal() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val storeScope = TestScope(dispatcher)
        val ds = FakeReferralDataSource()
        val store = SharedReferralSourcePromptStore(ds, storeScope, nowMillis = { nowMs })

        store.ensureLoaded("user-1")
        store.ensureLoaded("user-1")
        storeScope.advanceUntilIdle()
        assertEquals(1, ds.readCount)
        assertEquals("user-1", store.state.value.account?.id)

        // Failed submit keeps prompt open and records failure
        ds.submitResult = DataResult.Error(ScreenError("referral_source_prompt_http_500", retryable = true, traceId = "tr-1"))
        store.submit("user-1", ReferralSourceOption.Other, "Meetup")
        storeScope.advanceUntilIdle()
        assertEquals("referral_source_prompt_http_500", store.state.value.saveFailure?.code)
        assertFalse(store.state.value.account!!.answeredOrSkipped)

        // Retry succeeds and clears failure + marks answered
        ds.submitResult =
            DataResult.Content(
                ReferralSourcePromptAccount(
                    id = "user-1",
                    referralSource = "other",
                    referralSourceOther = "Meetup",
                    profileSetupCompletedAt = "2026-11-20T00:00:00Z",
                )
            )
        store.submit("user-1", ReferralSourceOption.Other, "Meetup")
        storeScope.advanceUntilIdle()
        assertNull(store.state.value.saveFailure)
        assertTrue(store.state.value.account!!.answeredOrSkipped)

        // Session dismiss is cleared on sign-out
        store.dismissForSession("user-1")
        assertEquals("user-1", store.state.value.dismissedForUserId)
        store.resetOnSignOut()
        assertNull(store.state.value.dismissedForUserId)
        assertNull(store.state.value.account)
    }
}
