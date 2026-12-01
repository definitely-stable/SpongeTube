package io.github.definitelystable.spongetube.playback.bridge

import io.github.definitelystable.spongetube.core.engine.ReserveExecutionReport
import io.github.definitelystable.spongetube.core.engine.ReserveExecutionStop
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class TimelineReservePassesTest {
    private class Harness {
        var position = 1_000_000L
        val calls = mutableListOf<Long>()
        var refreshCount = 0
        var operation: suspend (Long) -> ReserveExecutionReport = { report(it) }
        var refreshOperation: suspend () -> Unit = {}
        val owner = Thread.currentThread()
        val passes = TimelineReservePasses(
            checkOwner = { check(Thread.currentThread() === owner) },
            readPositionUs = { position },
            fill = { head, _, _ -> calls += head; operation(head) },
            refresh = { refreshCount++; refreshOperation() },
            readCoverage = { head -> TimelineReserveReading(head, 20_000_000L - head, 20_000_000L) },
        )
    }

    @Test
    fun samplesCurrentPositionForEveryExplicitPassAndAfterRefresh() = runBlocking {
        val h = Harness()
        h.operation = { head -> h.position = 2_000_000L; report(head) }
        val first = assertInstanceOf(TimelineReserveResult.Completed::class.java, h.passes.fillOnce(1, 1))
        assertEquals(1_000_000L, first.plannedAtUs)
        assertEquals(2_000_000L, first.current.playheadUs)
        assertEquals(18_000_000L, first.current.durableReserveUs)
        h.position = 5_000_000L
        h.operation = { report(it) }
        val second = assertInstanceOf(TimelineReserveResult.Completed::class.java, h.passes.fillOnce(1, 1))
        assertEquals(5_000_000L, second.plannedAtUs)
        assertEquals(15_000_000L, second.current.durableReserveUs)
        assertEquals(listOf(1_000_000L, 5_000_000L), h.calls)
        assertEquals(first.generation, second.generation)
        assertEquals(2, h.refreshCount)
        h.passes.close()
    }

    @Test
    fun seekCancelsActivePassAndNextExplicitPassUsesNewGeneration() = runBlocking {
        withTimeout(5_000) {
            val h = Harness()
            val entered = CompletableDeferred<Unit>()
            val closed = CompletableDeferred<Unit>()
            h.operation = {
                try { entered.complete(Unit); awaitCancellation() }
                finally { closed.complete(Unit) }
            }
            val old = async { h.passes.fillOnce(1, 1) }
            entered.await()
            h.position = 8_000_000L
            h.passes.invalidate()
            assertEquals(TimelineReserveResult.Invalidated(0), old.await())
            assertTrue(closed.isCompleted)
            assertEquals(0, h.refreshCount)
            assertEquals(listOf(1_000_000L), h.calls)
            h.operation = { report(it) }
            val next = assertInstanceOf(TimelineReserveResult.Completed::class.java, h.passes.fillOnce(1, 1))
            assertEquals(1L, next.generation)
            assertEquals(8_000_000L, next.plannedAtUs)
            h.passes.close()
        }
    }

    @Test
    fun seekDuringFinalRefreshDiscardsOldReport() = runBlocking {
        withTimeout(5_000) {
            val h = Harness()
            val entered = CompletableDeferred<Unit>()
            h.refreshOperation = { entered.complete(Unit); awaitCancellation() }
            val old = async { h.passes.fillOnce(1, 1) }
            entered.await()
            h.passes.invalidate()
            assertEquals(TimelineReserveResult.Invalidated(0), old.await())
            h.passes.close()
        }
    }

    @Test
    fun invalidatedPassRetainsSlotUntilItsChildFinishes() = runBlocking {
        withTimeout(5_000) {
            val h = Harness()
            val entered = CompletableDeferred<Unit>()
            val cleaning = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            h.operation = {
                try { entered.complete(Unit); awaitCancellation() }
                finally {
                    withContext(NonCancellable) {
                        cleaning.complete(Unit)
                        release.await()
                    }
                }
            }
            val old = async { h.passes.fillOnce(1, 1) }
            entered.await()
            h.passes.invalidate()
            cleaning.await()
            try {
                assertTrue(runCatching { h.passes.fillOnce(1, 1) }.exceptionOrNull() is IllegalStateException)
                assertEquals(1, h.calls.size)
            } finally {
                release.complete(Unit)
            }
            assertEquals(TimelineReserveResult.Invalidated(0), old.await())
            h.passes.close()
        }
    }

    @Test
    fun callerCancellationPropagatesRatherThanBecomingSeek() = runBlocking {
        withTimeout(5_000) {
            val h = Harness()
            val entered = CompletableDeferred<Unit>()
            val closed = CompletableDeferred<Unit>()
            h.operation = {
                try { entered.complete(Unit); awaitCancellation() }
                finally { closed.complete(Unit) }
            }
            val work = async { h.passes.fillOnce(1, 1) }
            entered.await()
            work.cancelAndJoin()
            assertTrue(work.isCancelled)
            assertTrue(closed.isCompleted)
            h.operation = { report(it) }
            assertInstanceOf(TimelineReserveResult.Completed::class.java, h.passes.fillOnce(1, 1))
            h.passes.close()
        }
    }

    @Test
    fun closeCancelsAndJoinsPassAndRejectsFutureWork() = runBlocking {
        withTimeout(5_000) {
            val h = Harness()
            val entered = CompletableDeferred<Unit>()
            val closed = CompletableDeferred<Unit>()
            h.operation = {
                try { entered.complete(Unit); awaitCancellation() }
                finally { closed.complete(Unit) }
            }
            val work = async { h.passes.fillOnce(1, 1) }
            entered.await()
            h.passes.close()
            assertTrue(closed.isCompleted)
            assertEquals(TimelineReserveResult.Invalidated(0), work.await())
            assertTrue(runCatching { h.passes.fillOnce(1, 1) }.exceptionOrNull() is IllegalStateException)
            h.passes.close()
        }
    }

    private companion object {
        fun report(head: Long) = ReserveExecutionReport(
            ReserveExecutionStop.TARGET_REACHED, 0, 1, head + 1,
            emptyList(), emptyList(), false, null,
        )
    }
}
