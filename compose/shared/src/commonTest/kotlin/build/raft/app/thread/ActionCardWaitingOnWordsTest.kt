package build.raft.app.thread

import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * The waiting row's fixed words wrap whole (web `keep-all`, slock #17680, #proj-raft-ui:#339): a
 * long name never leaves "回" on one line and "答" on the next. The spaces beside the name stay
 * breakable, so the line still breaks between the words and the name.
 */
class ActionCardWaitingOnWordsTest {
    @Test
    fun chineseWordsAreJoinedAndTheSpaceBesideTheNameStaysBreakable() {
        assertEquals(" 回⁠答", waitingOnWords(" 回答"))
        assertEquals("等 ", waitingOnWords("等 "))
        assertEquals("等⁠待 ", waitingOnWords("等待 "))
        assertEquals(" の⁠回⁠答⁠を⁠待⁠っ⁠て⁠い⁠ま⁠す", waitingOnWords(" の回答を待っています"))
    }

    @Test
    fun englishWordsGetNoBreakSpacesOnlyInside() {
        assertEquals(" to answer", waitingOnWords(" to answer"))
        assertEquals("Waiting on ", waitingOnWords("Waiting on "))
    }

    @Test
    fun noWordsStayAsTheyAre() {
        assertEquals("", waitingOnWords(""))
        assertEquals(" ", waitingOnWords(" "))
    }
}
