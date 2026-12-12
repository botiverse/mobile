package build.raft.app

import build.raft.app.data.APP_LINK_HANDLE_FRESH_MILLIS
import build.raft.app.data.AppLinkActionResult
import build.raft.app.data.AppLinkApp
import build.raft.app.data.AppLinkBlockCard
import build.raft.app.data.AppLinkExecuted
import build.raft.app.data.AppLinkResult
import build.raft.app.data.CardStack
import build.raft.app.data.RaftAppLinkCardV2
import build.raft.app.data.RaftLinkCardButtonAction
import build.raft.app.data.RaftLinkCardButtonVariant
import build.raft.app.data.RaftLinkCardV2Element
import build.raft.app.thread.ThreadAppLinkCardActionHost
import build.raft.app.thread.ThreadAppLinkCardPress
import build.raft.app.thread.linkCardPressWorkScope
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * #proj-stamp:#270 (web `hold()` in `linkCardExecute.tsx`): an undo-window button (Stamp's Approve)
 * is never lost to its card going away. The card leaving the screen or the app going to the
 * background sends a counting window at once, exactly once; Undo before that sends nothing; a
 * re-read before the countdown that the card leaves during still ends in the execute.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ThreadAppLinkCardPressFlushTest {
    private val url = "https://stamp.example.test/pr/42"
    private val now = 100 * 60_000L
    private val windowMs = 5_000L
    private val approve =
        RaftLinkCardV2Element.Button("Approve", RaftLinkCardButtonVariant.Default, RaftLinkCardButtonAction.Execute("approve", confirm = false, undoWindowMs = windowMs))

    private fun card(handle: String?, readAt: Long?) =
        AppLinkResult.Card(
            url = url,
            app = AppLinkApp("Stamp", null),
            title = "PR 42",
            block = AppLinkBlockCard("PR 42", RaftAppLinkCardV2("root", mapOf("root" to CardStack(children = listOf("approve")), "approve" to approve)), businessRevision = "br-1"),
            chip = false,
            handles = handle?.let { mapOf("approve" to it) }.orEmpty(),
            readAtMillis = readAt,
        )

    private class Recorder {
        val events = mutableListOf<String>()
        val executes get() = events.filter { it.startsWith("execute:") }.map { it.removePrefix("execute:") }
        val toasts = mutableListOf<String>()
    }

    private fun press(
        scope: CoroutineScope,
        recorder: Recorder,
        readAt: Long? = now,
        reread: suspend () -> Boolean = { true },
        fresh: AppLinkResult.Card? = card("h-fresh", now),
    ): ThreadAppLinkCardPress {
        val host =
            ThreadAppLinkCardActionHost(
                prepare = { _, _ -> error("not a prepare button") },
                execute = { handle, _, _ ->
                    recorder.events += "execute:$handle"
                    AppLinkActionResult.Ok(AppLinkExecuted("op-1", "done", null))
                },
                reread = {
                    recorder.events += "reread"
                    reread()
                },
                toast = { recorder.toasts += it },
                held = { fresh },
                nowMillis = { now },
            )
        return ThreadAppLinkCardPress(card("h-1", readAt), host, scope, "failed", "Undo", "refresh failed", "changed")
    }

    private fun ThreadAppLinkCardPress.approveButton() = assertNotNull(button(approve, approve.action as RaftLinkCardButtonAction.Execute))

    private fun ThreadAppLinkCardPress.click() = approveButton().onClick()

    private fun TestScope.halfWindow() {
        advanceTimeBy(windowMs / 2)
        runCurrent()
    }

    @Test
    fun theWindowEndingSendsOnce() = runTest {
        val recorder = Recorder()
        val press = press(this, recorder)
        press.click()
        halfWindow()
        assertEquals("Undo", press.approveButton().label)
        assertTrue(recorder.executes.isEmpty())
        advanceUntilIdle()
        assertEquals(listOf("h-1"), recorder.executes)
    }

    @Test
    fun theCardLeavingSendsTheCountingWindowAtOnceAndOnlyOnce() = runTest {
        val recorder = Recorder()
        val press = press(this, recorder)
        press.click()
        halfWindow()
        val leftAt = testScheduler.currentTime
        press.leave()
        runCurrent()
        assertEquals(listOf("h-1"), recorder.executes)
        assertEquals(leftAt, testScheduler.currentTime, "sent at once, not when the window would have ended")
        // Undo is gone: the button no longer counts down.
        assertFalse(press.approveButton().label == "Undo")
        // The cancelled timer, a second leave and the app stopping send nothing more.
        press.leave()
        press.background()
        advanceUntilIdle()
        assertEquals(listOf("h-1"), recorder.executes)
    }

    @Test
    fun undoBeforeTheCardLeavesSendsNothing() = runTest {
        val recorder = Recorder()
        val press = press(this, recorder)
        press.click()
        halfWindow()
        press.click() // Undo
        press.leave()
        press.background()
        advanceUntilIdle()
        assertTrue(recorder.executes.isEmpty())
        assertFalse(press.busy)
    }

    @Test
    fun theAppStoppingSendsTheCountingWindowAtOnce() = runTest {
        val recorder = Recorder()
        val press = press(this, recorder)
        press.click()
        halfWindow()
        press.background()
        runCurrent()
        assertEquals(listOf("h-1"), recorder.executes)
        advanceUntilIdle()
        assertEquals(listOf("h-1"), recorder.executes)
        // Back in the foreground, a new press counts down its window again.
        press.foreground()
        press.card = card("h-2", now)
        press.click()
        halfWindow()
        assertEquals(listOf("h-1"), recorder.executes)
        advanceUntilIdle()
        assertEquals(listOf("h-1", "h-2"), recorder.executes)
    }

    @Test
    fun theCardLeavingDuringTheReadBeforeTheCountdownStillExecutesAfterTheRead() = runTest {
        val recorder = Recorder()
        val read = CompletableDeferred<Boolean>()
        val press = press(this, recorder, readAt = now - APP_LINK_HANDLE_FRESH_MILLIS - 1, reread = { read.await() })
        press.click()
        runCurrent()
        assertEquals(listOf("reread"), recorder.events)
        assertTrue(press.busy)
        press.leave()
        runCurrent()
        assertTrue(recorder.executes.isEmpty())
        val readAt = testScheduler.currentTime
        read.complete(true)
        runCurrent()
        // Nobody is there to Undo it: the fresh handle is sent as soon as the read is back.
        assertEquals(listOf("h-fresh"), recorder.executes)
        assertEquals(readAt, testScheduler.currentTime)
        advanceUntilIdle()
        assertEquals(listOf("h-fresh"), recorder.executes)
        assertFalse(press.busy)
    }

    @Test
    fun theAppStoppingDuringTheReadBeforeTheCountdownSendsOnceTheReadIsBack() = runTest {
        val recorder = Recorder()
        val read = CompletableDeferred<Boolean>()
        val press = press(this, recorder, readAt = null, reread = { read.await() })
        press.click()
        runCurrent()
        press.background()
        read.complete(true)
        runCurrent()
        assertEquals(listOf("h-fresh"), recorder.executes)
        advanceUntilIdle()
        assertEquals(listOf("h-fresh"), recorder.executes)
    }

    @Test
    fun aReadThatThrowsSaysSoAndFreesTheButton() = runTest {
        val recorder = Recorder()
        val press = press(this, recorder, readAt = 0L, reread = { error("network gone") })
        press.click()
        press.leave()
        advanceUntilIdle()
        assertTrue(recorder.executes.isEmpty())
        assertEquals(listOf("refresh failed"), recorder.toasts)
        assertFalse(press.busy)
    }

    @Test
    fun aPressReadThatDoesNotAnswerIn30SecondsSaysSoAndALateAnswerSendsNothing() = runTest {
        val recorder = Recorder()
        val read = CompletableDeferred<Boolean>()
        val press = press(this, recorder, readAt = 0L, reread = { read.await() })
        press.click()
        press.leave()
        advanceTimeBy(29_999L)
        runCurrent()
        assertTrue(press.busy, "still reading just before the bound")
        assertTrue(recorder.toasts.isEmpty())
        advanceTimeBy(1L)
        runCurrent()
        assertEquals(listOf("refresh failed"), recorder.toasts)
        assertFalse(press.busy, "never left on Working…")
        read.complete(true)
        advanceUntilIdle()
        assertTrue(recorder.executes.isEmpty(), "the late answer sends nothing")
        assertEquals(listOf("refresh failed"), recorder.toasts)
    }

    @Test
    fun aCardThatChangedDuringTheReadSaysSoAfterItLeft() = runTest {
        val recorder = Recorder()
        val read = CompletableDeferred<Boolean>()
        val press = press(this, recorder, readAt = 0L, reread = { read.await() }, fresh = card(handle = null, readAt = now))
        press.click()
        runCurrent()
        press.leave()
        read.complete(true)
        advanceUntilIdle()
        assertTrue(recorder.executes.isEmpty())
        assertEquals(listOf("changed"), recorder.toasts)
        assertFalse(press.busy)
    }

    @Test
    fun aCardLeavesNoJobBehindInTheSendScopeOnceItsWorkIsDone() = runTest {
        val sendScope = CoroutineScope(SupervisorJob())
        val sendJob = sendScope.coroutineContext[Job]!!
        try {
            // A card that is shown and leaves without a press adds nothing to the send scope.
            val idle = press(linkCardPressWorkScope(this, sendScope), Recorder())
            idle.leave()
            assertTrue(sendJob.children.none(), "a card that was only shown leaves no job")

            val recorder = Recorder()
            val read = CompletableDeferred<Boolean>()
            val press = press(linkCardPressWorkScope(this, sendScope), recorder, readAt = 0L, reread = { read.await() })
            press.click()
            runCurrent()
            assertEquals(1, sendJob.children.count(), "the re-read runs under the send scope")
            press.leave()
            runCurrent()
            assertEquals(1, sendJob.children.count(), "leaving does not cancel the re-read")
            read.complete(true)
            advanceUntilIdle()
            assertEquals(listOf("h-fresh"), recorder.executes)
            assertTrue(sendJob.children.none(), "after leave() and its work, the card has no job left in the send scope")
            assertTrue(sendJob.isActive, "the send scope itself goes on")
        } finally {
            sendScope.cancel()
        }
    }
}
