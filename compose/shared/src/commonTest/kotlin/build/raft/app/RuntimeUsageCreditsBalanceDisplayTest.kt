package build.raft.app

import kotlin.test.Test
import kotlin.test.assertEquals

/** #triage:#829 / #828: the credits balance is rounded down, never shown as more than is left. */
class RuntimeUsageCreditsBalanceDisplayTest {
    private fun show(balance: String, language: String = "en") = computerRuntimeUsageCreditsBalanceDisplay(balance, language)

    @Test
    fun oneOrMoreShowsTheWholePartRoundedDownWithGrouping() {
        assertEquals("62,495", show("62495.5163125000"))
        assertEquals("30,784", show("30784"))
        assertEquals("1", show("1.999"))
        assertEquals("999", show("999.9"))
        assertEquals("1,000,000", show("001000000.0"))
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
        assertEquals("62.495", show("62495.51", "pt"))
        assertEquals("62.495", show("62495.51", "es"))
        assertEquals("6495", show("6495.51", "es"))
        assertEquals("62 495", show("62495.51", "ru"))
        assertEquals("62,495", show("62495.51", "zh"))
        assertEquals("0,51", show("0.5163", "pt"))
        assertEquals("0,51", show("0.5163", "ru"))
        assertEquals("0.51", show("0.5163", "ja"))
    }
}
