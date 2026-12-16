package build.raft.app

import build.raft.app.data.ThreadOutlineItem
import build.raft.app.data.parseSharedThreadOutlinePage
import build.raft.app.thread.RaftThreadMessageItem
import build.raft.app.thread.ThreadOutlineMinListWidth
import build.raft.app.thread.ThreadOutlineOriginJumpStep
import build.raft.app.thread.threadOutlineCurrentIndex
import build.raft.app.thread.threadOutlineItems
import build.raft.app.thread.threadOutlineOriginJumpStep
import build.raft.app.thread.threadOutlineReserveRailInset
import build.raft.designsystem.theme.RaftPointerInput
import build.raft.designsystem.theme.RaftScale
import androidx.compose.ui.unit.dp
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The thread timeline's rules, as the web's (botiverse/slock #13534, a9bf79d66). */
class ThreadOutlineRulesTest {
    private fun item(id: String, seq: Long, sender: String = "u1") =
        ThreadOutlineItem(id = id, seq = seq, createdAt = "2026-11-08T06:00:00.000Z", senderId = sender, senderName = "Ann", preview = "text $id")

    private fun message(
        id: String,
        seq: Long?,
        kind: String = "human",
        type: String = "Chat",
        delegated: Boolean = false,
        deletedAt: String? = null,
    ) = RaftThreadMessageItem(
        id = id,
        authorId = "u1",
        authorName = "Ann",
        authorKind = kind,
        messageType = type,
        delegatedBy = if (delegated) build.raft.app.model.MessageDelegatedBy(id = "a1", name = "Otter") else null,
        deletedAt = deletedAt,
        seq = seq,
        body = "**hello**\n  world",
        timestampLabel = "2026-11-08T06:00:00.000Z",
    )

    @Test
    fun parsesTheServersPageNewestFirstAndDropsRowsWithoutIdOrSeq() {
        // Shape of humanOutline.api.test.ts (slock a9bf79d66).
        val page =
            parseSharedThreadOutlinePage(
                """{"items":[{"id":"m2","seq":12,"createdAt":"2026-11-08T06:00:00.000Z","senderId":"u1","senderName":"Ann","preview":"second","attachmentCount":0},
                {"id":"m1","seq":11,"createdAt":"2026-11-08T05:00:00.000Z","senderId":"u2","senderName":"Bo","preview":"","attachmentCount":2},
                {"id":"","seq":3}],"hasMore":true}"""
            )!!
        assertEquals(listOf("m2", "m1"), page.items.map { it.id })
        assertEquals(2, page.items[1].attachmentCount)
        assertTrue(page.hasMore)
        assertNull(parseSharedThreadOutlinePage("not json"))
    }

    @Test
    fun itemsKeepTheFirstMessageFirstAddNewerLiveRowsOnceAndDropRetractions() {
        val server = listOf(item("lead", 900), item("r1", 10), item("r2", 11))
        val loaded =
            listOf(
                message("r2", 11), // already listed
                message("r3", 13), // live, newer
                message("old", 5), // older than the page: the server's to list
                message("r1", 10, deletedAt = "x"), // retracted since
                message("agent", 14, kind = "agent"),
            )
        val items = threadOutlineItems(server, serverLoaded = true, leadingMessageId = "lead", origin = null, loadedMessages = loaded)
        assertEquals(listOf("lead", "r2", "r3"), items.map { it.id })
        assertTrue(threadOutlineItems(server, serverLoaded = false, "lead", null, loaded).isEmpty())
    }

    @Test
    fun theCurrentItemIsTheJumpTheFirstMessageOrTheLastAtOrBeforeTheTopMessage() {
        val items = listOf(item("lead", 900), item("a", 10), item("b", 20), item("c", 30))
        assertEquals(2, threadOutlineCurrentIndex(items, "lead", topMessageId = "x", topSeq = 25, jumpedId = null))
        assertEquals(3, threadOutlineCurrentIndex(items, "lead", topMessageId = "x", topSeq = 25, jumpedId = "c"))
        assertEquals(0, threadOutlineCurrentIndex(items, "lead", topMessageId = "lead", topSeq = null, jumpedId = null))
        assertEquals(0, threadOutlineCurrentIndex(items, "lead", topMessageId = "x", topSeq = 5, jumpedId = null))
        assertEquals(-1, threadOutlineCurrentIndex(items.drop(1), "lead", topMessageId = "x", topSeq = 5, jumpedId = null))
    }

    @Test
    fun aJumpToTheFirstMessageLoadsTheThreadsStartThenPinsItsRow() {
        fun step(canLoadMoreBefore: Boolean, status: String = "idle", shown: Boolean = true, request: Int = 1, consumed: Int = 0) =
            threadOutlineOriginJumpStep(request, consumed, canLoadMoreBefore, status, shown)
        assertEquals(ThreadOutlineOriginJumpStep.Idle, step(canLoadMoreBefore = true, request = 0))
        assertEquals(ThreadOutlineOriginJumpStep.Idle, step(canLoadMoreBefore = false, request = 2, consumed = 2))
        assertEquals(ThreadOutlineOriginJumpStep.LoadOlder, step(canLoadMoreBefore = true))
        assertEquals(ThreadOutlineOriginJumpStep.Wait, step(canLoadMoreBefore = true, status = "loading"))
        assertEquals(ThreadOutlineOriginJumpStep.GiveUp, step(canLoadMoreBefore = true, status = "error"))
        assertEquals(ThreadOutlineOriginJumpStep.Pin, step(canLoadMoreBefore = false))
        assertEquals(ThreadOutlineOriginJumpStep.Pin, step(canLoadMoreBefore = false, status = "error"))
        assertEquals(ThreadOutlineOriginJumpStep.Wait, step(canLoadMoreBefore = false, shown = false))
    }

    @Test
    fun reserveRailInsetMatchesWideThresholdsAndPreReservesBeforeServerOutlineLoads() {
        val fourHuman =
            listOf(
                message("lead", 900),
                message("r1", 10),
                message("r2", 11),
                message("r3", 12),
                message("r4", 13),
            )
        // Compact, touch, or narrow (< 600dp) never reserves the rail inset (rd#1684 / slock#19288).
        assertEquals(600.dp, ThreadOutlineMinListWidth)
        assertFalse(
            threadOutlineReserveRailInset(
                scale = RaftScale.Compact,
                pointerInput = RaftPointerInput.Fine,
                listWidth = ThreadOutlineMinListWidth,
                serverItems = emptyList(),
                serverLoaded = false,
                leadingMessageId = "lead",
                origin = null,
                loadedMessages = fourHuman,
            )
        )
        assertFalse(
            threadOutlineReserveRailInset(
                scale = RaftScale.Wide,
                pointerInput = RaftPointerInput.Touch,
                listWidth = 800.dp,
                serverItems = emptyList(),
                serverLoaded = false,
                leadingMessageId = "lead",
                origin = null,
                loadedMessages = fourHuman,
            )
        )
        assertFalse(
            threadOutlineReserveRailInset(
                scale = RaftScale.Wide,
                pointerInput = RaftPointerInput.Fine,
                listWidth = ThreadOutlineMinListWidth - 1.dp,
                serverItems = emptyList(),
                serverLoaded = false,
                leadingMessageId = "lead",
                origin = null,
                loadedMessages = fourHuman,
            )
        )
        // Wide + Fine pointer + >= 600dp pre-reserves on Frame 1 before serverLoaded when >=4 non-leading human rows exist.
        assertTrue(
            threadOutlineReserveRailInset(
                scale = RaftScale.Wide,
                pointerInput = RaftPointerInput.Fine,
                listWidth = ThreadOutlineMinListWidth,
                serverItems = emptyList(),
                serverLoaded = false,
                leadingMessageId = "lead",
                origin = null,
                loadedMessages = fourHuman,
            )
        )
        // Non-outline rows (leading, agent, system, delegated, retracted, duplicate, unsequenced) do not count.
        val notEnoughHuman =
            listOf(
                message("lead", 900),
                message("r1", 10),
                message("r1", 10), // duplicate id
                message("r2", 11),
                message("r3", 12),
                message("agent", 13, kind = "agent"),
                message("sys", 14, type = "System"),
                message("del", 15, delegated = true),
                message("retracted", 16, deletedAt = "2026-11-08T06:01:00.000Z"),
                message("local", null),
            )
        assertFalse(
            threadOutlineReserveRailInset(
                scale = RaftScale.Wide,
                pointerInput = RaftPointerInput.Fine,
                listWidth = ThreadOutlineMinListWidth,
                serverItems = emptyList(),
                serverLoaded = false,
                leadingMessageId = "lead",
                origin = null,
                loadedMessages = notEnoughHuman,
            )
        )
        // Once serverLoaded is true, follows exact server outline truth (even when local page has fewer or more).
        val serverFour = listOf(item("lead", 900), item("s1", 1), item("s2", 2), item("s3", 3), item("s4", 4))
        assertTrue(
            threadOutlineReserveRailInset(
                scale = RaftScale.Wide,
                pointerInput = RaftPointerInput.Fine,
                listWidth = ThreadOutlineMinListWidth,
                serverItems = serverFour,
                serverLoaded = true,
                leadingMessageId = "lead",
                origin = null,
                loadedMessages = emptyList(),
            )
        )
        assertFalse(
            threadOutlineReserveRailInset(
                scale = RaftScale.Wide,
                pointerInput = RaftPointerInput.Fine,
                listWidth = ThreadOutlineMinListWidth,
                serverItems = serverFour.take(4), // lead + 3 replies (< 4)
                serverLoaded = true,
                leadingMessageId = "lead",
                origin = null,
                loadedMessages = emptyList(),
            )
        )
    }
}
