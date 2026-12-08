package build.raft.app.nav

import build.raft.app.settings.HOME_SEARCH_PAGE
import build.raft.app.thread.THREAD_PAGE
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class RaftStackPageHostImeActiveTest {
    @Test
    fun pushedNonAutoFocusPageDefersHostImeUntilSettledWhilePopAndSearchConnectImmediately() {
        assertFalse(
            raftStackPageHostImeActive(top = false, settled = true, pushed = false, pageName = THREAD_PAGE),
            "covered page never receives host IME",
        )
        assertFalse(
            raftStackPageHostImeActive(top = true, settled = false, pushed = true, pageName = THREAD_PAGE),
            "pushed thread stays at 0px during slide so departing IME hide does not relayout incoming list",
        )
        assertTrue(
            raftStackPageHostImeActive(top = true, settled = true, pushed = true, pageName = THREAD_PAGE),
            "settled pushed thread connects live host IME immediately",
        )
        assertTrue(
            raftStackPageHostImeActive(top = true, settled = false, pushed = false, pageName = THREAD_PAGE),
            "pop target reconnects host IME immediately",
        )
        assertTrue(
            raftStackPageHostImeActive(top = true, settled = false, pushed = true, pageName = HOME_SEARCH_PAGE),
            "Search auto-focuses input on push and keeps live host IME during slide",
        )
    }
}
