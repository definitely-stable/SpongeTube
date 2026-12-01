package io.github.definitelystable.spongetube

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class M4ReserveLabTeardownTest {
    @Test
    fun cancelledCallerStillPublishesAfterBothClosuresOnCallerThread() = runBlocking {
        withTimeout(10_000) {
            val entered = CompletableDeferred<Unit>()
            val events = mutableListOf<String>()
            val caller = Thread.currentThread()
            val job = launch {
                try {
                    entered.complete(Unit)
                    awaitCancellation()
                } finally {
                    completeLabTeardown(
                        ioDispatcher = Dispatchers.Default,
                        closeRuntime = { events += "runtime" },
                        closeStore = { events += "store" },
                        publish = { failure ->
                            assertNull(failure)
                            assertSame(caller, Thread.currentThread())
                            events += "published"
                        },
                    )
                }
            }
            entered.await()
            job.cancelAndJoin()
            assertTrue(job.isCancelled)
            assertEquals(listOf("runtime", "store", "published"), events)
        }
    }

    @Test
    fun cancellationDuringIoClosureDoesNotSkipPublication() = runBlocking {
        withTimeout(10_000) {
            val entered = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            val events = mutableListOf<String>()
            val job = launch {
                completeLabTeardown(
                    ioDispatcher = Dispatchers.Default,
                    closeRuntime = {
                        entered.complete(Unit)
                        release.await()
                        events += "runtime"
                    },
                    closeStore = { events += "store" },
                    publish = {
                        assertNull(it)
                        events += "published"
                    },
                )
            }
            entered.await()
            job.cancel()
            release.complete(Unit)
            job.join()
            assertTrue(job.isCancelled)
            assertEquals(listOf("runtime", "store", "published"), events)
        }
    }

    @Test
    fun runtimeFailureStillClosesStoreAndReportsBothFailures() = runBlocking {
        val runtimeFailure = IllegalStateException("runtime close")
        val storeFailure = IllegalStateException("store close")
        var observed: Throwable? = null
        completeLabTeardown(
            ioDispatcher = Dispatchers.Default,
            closeRuntime = { throw runtimeFailure },
            closeStore = { throw storeFailure },
            publish = { observed = it },
        )
        assertSame(runtimeFailure, observed)
        assertEquals(listOf(storeFailure), runtimeFailure.suppressed.toList())
    }

    @Test
    fun storeFailureCannotPublishSuccessfulShutdown() = runBlocking {
        val storeFailure = IllegalStateException("store close")
        var observed: Throwable? = null
        completeLabTeardown(
            ioDispatcher = Dispatchers.Default,
            closeRuntime = {},
            closeStore = { throw storeFailure },
            publish = { observed = it },
        )
        assertSame(storeFailure, observed)
    }
}
