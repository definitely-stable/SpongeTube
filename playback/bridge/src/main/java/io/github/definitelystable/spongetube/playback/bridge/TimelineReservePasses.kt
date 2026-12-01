package io.github.definitelystable.spongetube.playback.bridge

import io.github.definitelystable.spongetube.core.engine.ReserveExecutionReport
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/** A current-position observation, not Media3 buffered position or bytes. */
data class TimelineReserveReading(
    val playheadUs: Long,
    val durableReserveUs: Long,
    val durablePlayableEndUs: Long?,
)

sealed interface TimelineReserveResult {
    data class Completed(
        val generation: Long,
        val plannedAtUs: Long,
        val execution: ReserveExecutionReport,
        val current: TimelineReserveReading,
    ) : TimelineReserveResult

    /** No obsolete execution report or coverage is exposed as current. */
    data class Invalidated(val plannedGeneration: Long) : TimelineReserveResult
}

/**
 * Confined to one owner dispatcher (the player's application looper).
 * One explicit pass, no queue, no autonomous scope or automatic replacement.
 * The child belongs to the calling coroutine; timeline invalidation cancels
 * only that child, while cancellation of the caller still propagates.
 */
internal class TimelineReservePasses(
    private val checkOwner: () -> Unit,
    private val readPositionUs: () -> Long,
    private val fill: suspend (Long, Long, Int) -> ReserveExecutionReport,
    private val refresh: suspend () -> Unit,
    private val readCoverage: (Long) -> TimelineReserveReading,
) {
    private var generation = 0L
    private var active: Deferred<TimelineReserveResult.Completed>? = null
    private var closed = false

    fun invalidate() {
        checkOwner()
        check(generation < Long.MAX_VALUE) { "timeline generation exhausted" }
        generation++
        active?.cancel()
    }

    suspend fun fillOnce(targetReserveUs: Long, maxFetchUnits: Int): TimelineReserveResult =
        coroutineScope {
            checkOwner()
            check(!closed) { "timeline reserve is closed" }
            check(active == null) { "a timeline reserve pass is already active" }
            require(targetReserveUs > 0)
            require(maxFetchUnits in 1..128)
            currentCoroutineContext().ensureActive()
            val captured = generation
            val playhead = readPositionUs()
            require(playhead >= 0)
            val work = async(start = CoroutineStart.LAZY) {
                val execution = fill(playhead, targetReserveUs, maxFetchUnits)
                currentCoroutineContext().ensureActive()
                checkOwner()
                refresh()
                currentCoroutineContext().ensureActive()
                checkOwner()
                val observed = readPositionUs()
                require(observed >= 0)
                val reading = readCoverage(observed)
                check(reading.playheadUs == observed) { "coverage does not match observed playhead" }
                TimelineReserveResult.Completed(captured, playhead, execution, reading)
            }
            active = work
            try {
                val result = work.await()
                currentCoroutineContext().ensureActive()
                checkOwner()
                if (closed || captured != generation) {
                    TimelineReserveResult.Invalidated(captured)
                } else {
                    result
                }
            } catch (cancelled: CancellationException) {
                currentCoroutineContext().ensureActive()
                checkOwner()
                if (closed || captured != generation) {
                    TimelineReserveResult.Invalidated(captured)
                } else {
                    throw cancelled
                }
            } finally {
                // Invalidation may resume await before a cancelled child has
                // finished closing its reserve lease. Keep the slot occupied.
                withContext(NonCancellable) {
                    work.cancel()
                    work.join()
                    checkOwner()
                    if (active === work) active = null
                }
            }
        }

    suspend fun close() {
        checkOwner()
        withContext(NonCancellable) {
            if (!closed) {
                closed = true
                invalidate()
            }
            // No new pass can be admitted after close; wait for its child.
            active?.join()
        }
    }
}
