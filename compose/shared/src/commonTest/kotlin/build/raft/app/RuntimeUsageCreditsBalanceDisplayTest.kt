package build.raft.app

import kotlin.test.Test
import kotlin.test.assertEquals

/** #triage:#829 / #828: 1 or more rounds to the nearest whole number (as the Codex CLI); below 1 keeps two significant digits, rounded down. */
class RuntimeUsageCreditsBalanceDisplayTest {
    private fun show(balance: String, language: String = "en") = computerRuntimeUsageCreditsBalanceDisplay(balance, language)

    @Test
    fun oneOrMoreRoundsToTheNearestWholeNumberWithGrouping() {
        assertEquals("62,496", show("62495.5163125000"))
        assertEquals("62,495", show("62495.4999"))
        assertEquals("30,784", show("30784"))
        assertEquals("13", show("12.5"))
        assertEquals("2", show("1.999"))
        assertEquals("1", show("1.0"))
        assertEquals("1,000", show("999.9"))
        assertEquals("1,000,000", show("001000000.0"))
        assertEquals("1,000,000", show("999999.5"))
    }

    @Test
    fun belowOneKeepsAtMostTwoSignificantDigitsRoundedDown() {
        assertEquals("0.51", show("0.5163"))
        assertEquals("0.0004", show("0.0004"))
        assertEquals("0.00041", show("0.000419"))
        assertEquals("0.5", show("0.50"))
        assertEquals("0.99", show("0.999"))
    }

    @Test
    fun zeroReadsZero() {
        assertEquals("0", show("0"))
        assertEquals("0", show("0.0000"))
        assertEquals("0", show("-0"))
    }

    @Test
    fun anythingElseIsShownAsSent() {
        assertEquals("lots", show("lots"))
        assertEquals("1e5", show("1e5"))
        assertEquals("-0.5", show("-0.5"))
        assertEquals("-12.5", show("-12.5"))
        assertEquals("", show(""))
        assertEquals(".5", show(".5"))
    }

    @Test
    fun negativeWholeNumbersKeepTheirSignAndGrouping() {
        assertEquals("-1,234", show("-1234"))
    }

    @Test
    fun separatorsFollowTheLanguage() {
        assertEquals("62.496", show("62495.51", "pt"))
        assertEquals("62.496", show("62495.51", "es"))
        assertEquals("6496", show("6495.51", "es"))
        assertEquals("10.000", show("9999.5", "es"))
        assertEquals("62\u00A0496", show("62495.51", "ru"))
        assertEquals("62,496", show("62495.51", "zh"))
        assertEquals("0,51", show("0.5163", "pt"))
        assertEquals("0,51", show("0.5163", "ru"))
        assertEquals("0.51", show("0.5163", "ja"))
    }
}
