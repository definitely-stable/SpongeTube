package io.github.definitelystable.spongetube.core.engine

import java.io.InterruptedIOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout

@OptIn(SpongeBridgeApi::class)
@Timeout(value = 20, unit = TimeUnit.SECONDS)
class PlaybackReadDrainTest {
    @Test
    fun interruptedLoaderDoesNotReleaseDrainBeforeIoCleanup() = runBlocking {
        val h = BridgeHarness()
        h.fixture.seed(h.store, h.fixture.videoInit, h.fixture.video[0])
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val cleanup = CompletableDeferred<Unit>()
        // Hold the real coroutine on another dispatcher, including
        // cancellation cleanup, after the loader thread is interrupted.
        h.start(reader = LocalExtentReader { id ->
            withContext(Dispatchers.IO) {
                val handle = checkNotNull(h.store.reader.openRead(id))
                try {
                    withContext(NonCancellable) {
                        entered.complete(Unit)
                        release.await()
                    }
                    // Cancellation can arrive on return to the outer IO job.
                    handle
                } finally {
                    handle.close()
                    cleanup.complete(Unit)
                }
            }
        })
        val session = h.runtime.newReadSession()
        val failure = AtomicReference<Throwable>()
        val returned = CountDownLatch(1)
        val thread = Thread {
            try {
                session.open("v-1", 0, PlaybackReadSession.LENGTH_UNSET)
                session.read(ByteArray(1), 0, 1)
            } catch (error: Throwable) {
                failure.set(error)
            } finally {
                session.close()
                returned.countDown()
            }
        }.apply { isDaemon = true }
        thread.start()
        try {
            withTimeout(5_000) { entered.await() }
            thread.interrupt()
            assertTrue(withContext(Dispatchers.IO) { returned.await(5, TimeUnit.SECONDS) })
            assertInstanceOf(InterruptedIOException::class.java, failure.get())
            assertEquals(1, h.store.openHandles.get())
            assertEquals(setOf(session.readId), h.runtime.activeReadSessionIds())
            val shutdown = async(Dispatchers.Default) { h.runtime.shutdown() }
            try {
                // Wait until admission is closed, without admitting a leaked session.
                h.awaitCondition {
                    try {
                        h.runtime.newReadSession().close()
                        false
                    } catch (error: PlaybackBridgeException) {
                        error.failure == PlaybackBridgeFailure.RUNTIME_CLOSED
                    }
                }
                assertFalse(shutdown.isCompleted)
                assertFalse(cleanup.isCompleted)
            } finally {
                release.complete(Unit)
            }
            withTimeout(5_000) { shutdown.await() }
            assertTrue(cleanup.isCompleted)
            assertTrue(h.runtime.activeReadSessionIds().isEmpty())
            assertEquals(0, h.store.openHandles.get())
            assertEquals(1, h.events(PlaybackBridgeEventKind.CLOSE).size)
        } finally {
            release.complete(Unit)
            thread.interrupt()
            withContext(Dispatchers.IO) { thread.join(5_000) }
            session.close()
            h.runtime.shutdown()
        }
    }

    @Test
    fun closeWithoutActiveOperationReleasesHandleExactlyOnce() = runBlocking {
        val h = BridgeHarness()
        h.fixture.seed(h.store, h.fixture.videoInit, h.fixture.video[0])
        h.start()
        val session = h.runtime.newReadSession()
        try {
            session.open("v-1", 0, PlaybackReadSession.LENGTH_UNSET)
            assertEquals(1, session.read(ByteArray(1), 0, 1))
            assertEquals(1, h.store.openHandles.get())
            session.close()
            session.close()
            assertEquals(0, h.store.openHandles.get())
            assertTrue(h.runtime.activeReadSessionIds().isEmpty())
            assertEquals(1, h.events(PlaybackBridgeEventKind.CLOSE).size)
        } finally {
            session.close()
            h.runtime.shutdown()
        }
    }

    @Test
    fun unclosedSessionTimesOutWithIdentityAndCanDrainAfterClose() = runBlocking {
        val h = BridgeHarness().start(readDrainTimeoutMs = 100)
        val session = h.runtime.newReadSession()
        try {
            val error = runCatching { h.runtime.shutdown() }.exceptionOrNull()
            assertInstanceOf(IllegalStateException::class.java, error)
            assertTrue(error!!.message!!.contains(session.readId))
            val denied = runCatching { h.runtime.newReadSession() }.exceptionOrNull()
            assertEquals(
                PlaybackBridgeFailure.RUNTIME_CLOSED,
                assertInstanceOf(PlaybackBridgeException::class.java, denied).failure,
            )
            assertEquals(setOf(session.readId), h.runtime.activeReadSessionIds())
        } finally {
            session.close()
            h.runtime.shutdown()
        }
        assertTrue(h.runtime.activeReadSessionIds().isEmpty())
    }

    @Test
    fun concurrentShutdownCallersBothWaitForSessionClosure() = runBlocking {
        val h = BridgeHarness().start()
        val session = h.runtime.newReadSession()
        val a = async(Dispatchers.Default) { h.runtime.shutdown() }
        val b = async(Dispatchers.Default) { h.runtime.shutdown() }
        try {
            h.awaitCondition {
                try {
                    h.runtime.newReadSession().close()
                    false
                } catch (error: PlaybackBridgeException) {
                    error.failure == PlaybackBridgeFailure.RUNTIME_CLOSED
                }
            }
            assertFalse(a.isCompleted)
            assertFalse(b.isCompleted)
        } finally {
            session.close()
        }
        withTimeout(5_000) { a.await(); b.await() }
        assertTrue(h.runtime.activeReadSessionIds().isEmpty())
    }
}
