package build.raft.app.settings

import build.raft.app.data.parseSharedSettingsBillingSubscription
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/**
 * Verifies #wg-mobile-sync:#539 (slock#19201, #proj-commercial:#44): `settingsServerDeletePaidLoss`
 * matches web `paidPlanEndedByDelete` across active card subscriptions (including canceling at
 * period end and AppSumo + Stripe), non-grace prepaid Pro, and every non-paid/unpaid state.
 */
class SettingsServerDeletePaidLossTest {
    private fun parse(json: String) = assertNotNull(parseSharedSettingsBillingSubscription(json))

    @Test
    fun activeCardSubscriptionsReportSubscriptionLoss() {
        val regular =
            parse(
                """
                {"plan":"pro","source":"subscription","stripeConfigured":true,"subscription":{"status":"active","billingInterval":"monthly","currentPeriodEnd":null,"cancelAtPeriodEnd":false},"prepaid":null}
                """.trimIndent()
            )
        assertEquals(SettingsServerDeletePaidLoss.Subscription, settingsServerDeletePaidLoss(regular))

        val canceling =
            parse(
                """
                {"plan":"pro","source":"subscription","stripeConfigured":true,"subscription":{"status":"active","billingInterval":"monthly","currentPeriodEnd":"2027-01-31T00:00:00.000Z","cancelAtPeriodEnd":true},"prepaid":null}
                """.trimIndent()
            )
        assertEquals(SettingsServerDeletePaidLoss.Subscription, settingsServerDeletePaidLoss(canceling))

        val appSumoWithStripe =
            parse(
                """
                {"plan":"pro","source":"appsumo","sourceConflict":"appsumo_stripe","stripeConfigured":true,"subscription":{"status":"active","billingInterval":"monthly","currentPeriodEnd":null,"cancelAtPeriodEnd":false},"prepaid":null}
                """.trimIndent()
            )
        assertEquals(SettingsServerDeletePaidLoss.Subscription, settingsServerDeletePaidLoss(appSumoWithStripe))

        val bothSubscriptionAndPrepaid =
            parse(
                """
                {"plan":"pro","source":"subscription","stripeConfigured":true,"subscription":{"status":"active","billingInterval":"monthly","currentPeriodEnd":null,"cancelAtPeriodEnd":false},"prepaid":{"endsAt":"2027-01-31T00:00:00.000Z","graceEndsAt":"2027-02-07T00:00:00.000Z","inGrace":false,"seatQuantity":2}}
                """.trimIndent()
            )
        assertEquals(SettingsServerDeletePaidLoss.Subscription, settingsServerDeletePaidLoss(bothSubscriptionAndPrepaid))

        // Partial payload omitting stripeConfigured degrades cleanly instead of dropping the whole summary.
        val omittedStripeFlag =
            parse(
                """
                {"plan":"pro","source":"subscription","subscription":{"status":"active","billingInterval":"monthly","currentPeriodEnd":null,"cancelAtPeriodEnd":false},"prepaid":null}
                """.trimIndent()
            )
        assertEquals(SettingsServerDeletePaidLoss.Subscription, settingsServerDeletePaidLoss(omittedStripeFlag))
    }

    @Test
    fun unusedPrepaidProReportsPrepaidLossAndGraceDoesNot() {
        val activePrepaid =
            parse(
                """
                {"plan":"pro","source":"prepaid","stripeConfigured":true,"subscription":null,"prepaid":{"endsAt":"2027-01-31T00:00:00.000Z","graceEndsAt":"2027-02-07T00:00:00.000Z","inGrace":false,"seatQuantity":2}}
                """.trimIndent()
            )
        assertEquals(SettingsServerDeletePaidLoss.Prepaid, settingsServerDeletePaidLoss(activePrepaid))

        val inGracePrepaid =
            parse(
                """
                {"plan":"pro","source":"prepaid","stripeConfigured":true,"subscription":null,"prepaid":{"endsAt":"2027-01-31T00:00:00.000Z","graceEndsAt":"2027-02-07T00:00:00.000Z","inGrace":true,"seatQuantity":2}}
                """.trimIndent()
            )
        assertNull(settingsServerDeletePaidLoss(inGracePrepaid))
    }

    @Test
    fun freeFounderAppSumoAlonePastDueCanceledAndNullReportNoLoss() {
        assertNull(settingsServerDeletePaidLoss(null))

        val free = parse("""{"plan":"free","source":"server","stripeConfigured":true,"subscription":null,"prepaid":null}""")
        assertNull(settingsServerDeletePaidLoss(free))

        val founder = parse("""{"plan":"founder","source":"server","stripeConfigured":true,"subscription":null,"prepaid":null}""")
        assertNull(settingsServerDeletePaidLoss(founder))

        val appSumoAlone = parse("""{"plan":"pro","source":"appsumo","stripeConfigured":true,"subscription":null,"prepaid":null}""")
        assertNull(settingsServerDeletePaidLoss(appSumoAlone))

        val pastDue =
            parse(
                """
                {"plan":"pro","source":"subscription","stripeConfigured":true,"subscription":{"status":"past_due","billingInterval":"monthly","currentPeriodEnd":null,"cancelAtPeriodEnd":false},"prepaid":null}
                """.trimIndent()
            )
        assertNull(settingsServerDeletePaidLoss(pastDue))

        val canceled =
            parse(
                """
                {"plan":"pro","source":"subscription","stripeConfigured":true,"subscription":{"status":"canceled","billingInterval":"monthly","currentPeriodEnd":null,"cancelAtPeriodEnd":false},"prepaid":null}
                """.trimIndent()
            )
        assertNull(settingsServerDeletePaidLoss(canceled))
    }
}
