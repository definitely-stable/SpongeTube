package io.github.definitelystable.spongetube

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext

/**
 * One non-cancellable region covers physical teardown AND its publication.
 * Adding IO to NonCancellable in the outer withContext would return through
 * the cancelled caller dispatcher before the publication could execute.
 *
 * The caller enters on the UI dispatcher and owns the session mutex until
 * this function returns (or throws). Resource closure runs on IO; publication
 * runs back on the caller's dispatcher, still inside NonCancellable.
 */
internal suspend fun completeLabTeardown(
    ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    closeRuntime: suspend () -> Unit,
    closeStore: suspend () -> Unit,
    publish: (Throwable?) -> Unit,
) = withContext(NonCancellable) {
    val failure = withContext(ioDispatcher) {
        var firstFailure: Throwable? = null
        try {
            closeRuntime()
        } catch (error: Throwable) {
            firstFailure = error
        } finally {
            try {
                closeStore()
            } catch (error: Throwable) {
                val previous = firstFailure
                if (previous == null) {
                    firstFailure = error
                } else if (previous !== error) {
                    previous.addSuppressed(error)
                }
            }
        }
        firstFailure
    }
    publish(failure)
}
