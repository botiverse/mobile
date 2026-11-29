package build.raft.app.network

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull

class RaftRequestSchedulerTest {

    @Test
    fun outerTimeoutCancellationPropagatesInsteadOfWrappingAsRaftRequestTimeout() = runTest {
        val scheduler = RaftRequestScheduler(requestTimeoutMillis = 5_000L)
        var secondRequestStarted = false
        var caughtByCaller: Throwable? = null

        val result =
            withTimeoutOrNull(50L) {
                try {
                    scheduler.run(priority = RaftRequestPriority.Foreground, key = "first") {
                        delay(500L)
                        "first"
                    }
                } catch (error: Throwable) {
                    caughtByCaller = error
                    throw error
                }
                secondRequestStarted = true
                scheduler.run(priority = RaftRequestPriority.Foreground, key = "second") {
                    "second"
                }
            }

        assertNull(result)
        assertTrue(
            caughtByCaller is TimeoutCancellationException,
            "Outer timeout cancellation must propagate as TimeoutCancellationException, got $caughtByCaller",
        )
        assertFalse(
            secondRequestStarted,
            "Sequential follow-up request must not launch after an outer timeout cancels the coroutine",
        )
    }

    @Test
    fun innerSchedulerTimeoutStillThrowsRaftRequestTimeoutException() = runTest {
        val scheduler = RaftRequestScheduler(requestTimeoutMillis = 50L)

        val outerCompleted =
            withTimeout(5_000L) {
                val error =
                    assertFailsWith<RaftRequestTimeoutException> {
                        scheduler.run(
                            priority = RaftRequestPriority.Foreground,
                            key = "inner_only",
                            reason = "test",
                        ) {
                            delay(500L)
                        }
                    }
                assertTrue(error.message.orEmpty().contains("50ms"))
                assertTrue(currentCoroutineContext().isActive)
                "survived"
            }

        assertEquals("survived", outerCompleted)
    }

    @Test
    fun innerBlockWithTimeoutPropagatesWithoutMisattributionToSchedulerDeadline() = runTest {
        val scheduler = RaftRequestScheduler(requestTimeoutMillis = 5_000L)

        assertFailsWith<TimeoutCancellationException> {
            scheduler.run(priority = RaftRequestPriority.Foreground, key = "block_inner_timeout") {
                withTimeout(25L) {
                    delay(500L)
                }
            }
        }
    }

    @Test
    fun alreadyCancelledCoroutineFailsFastWithoutRunningBlockOrLogging() = runTest {
        val logs = mutableListOf<String>()
        val scheduler = RaftRequestScheduler(requestTimeoutMillis = 5_000L, logger = { logs += it })
        var blockInvoked = false
        var error: Throwable? = null

        withTimeoutOrNull(10L) {
            try {
                delay(500L)
            } finally {
                error =
                    runCatching {
                        scheduler.run(priority = RaftRequestPriority.Foreground, key = "after_cancel") {
                            blockInvoked = true
                            "should_not_run"
                        }
                    }.exceptionOrNull()
            }
        }

        assertTrue(
            error is TimeoutCancellationException,
            "Expected immediate TimeoutCancellationException, got $error",
        )
        assertFalse(blockInvoked, "Block preamble must not execute on an already-cancelled coroutine")
        assertTrue(logs.isEmpty(), "No request_start/request_finish logs should be emitted when already cancelled")
    }

    @Test
    fun nullableResultIsPreservedWithoutTriggeringTimeout() = runTest {
        val scheduler = RaftRequestScheduler(requestTimeoutMillis = 5_000L)

        val value: String? =
            scheduler.run(priority = RaftRequestPriority.Visible, key = "nullable") {
                null
            }

        assertNull(value)
    }
}
