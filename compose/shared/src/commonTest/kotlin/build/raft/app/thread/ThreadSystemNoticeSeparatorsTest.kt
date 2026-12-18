package build.raft.app.thread

import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Mirrors web `packages/web/tests/systemNoticeText.test.ts` (`bindSeparators`, botiverse/slock #19502):
 * a `" · "` separator binds to the word before it with a no-break space so a wrapped notice line
 * breaks after the dot, never before.
 */
class ThreadSystemNoticeSeparatorsTest {
    @Test
    fun wrappedNoticeLineBreaksAfterSeparatorNeverBeforeIt() {
        assertEquals(
            "Kirby set a reminder\u00a0· every 30 minutes\u00a0· first Dec 18, 13:02",
            bindSystemNoticeSeparators("Kirby set a reminder · every 30 minutes · first Dec 18, 13:02"),
        )
        assertEquals(
            "Kirby 设好了提醒\u00a0· 每 30 分钟",
            bindSystemNoticeSeparators("Kirby 设好了提醒 · 每 30 分钟"),
        )
        assertEquals(
            "no separator here",
            bindSystemNoticeSeparators("no separator here"),
        )
    }
}
