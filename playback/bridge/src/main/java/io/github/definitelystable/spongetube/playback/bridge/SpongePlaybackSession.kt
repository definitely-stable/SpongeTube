package io.github.definitelystable.spongetube.playback.bridge

import android.content.Context
import android.os.Looper
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import io.github.definitelystable.spongetube.core.engine.ExtentPlaybackResource
import io.github.definitelystable.spongetube.core.engine.InlinePlaybackResource
import io.github.definitelystable.spongetube.core.engine.PlaybackBridgeRuntime
import io.github.definitelystable.spongetube.core.engine.PlaybackRequirementSet
import io.github.definitelystable.spongetube.core.engine.SpongeBridgeApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Opt-in, single-item fixed-requirement session. A successfully created
 * session owns its player and runtime shutdown; the caller owns the store
 * and must not share or independently shut down this runtime. No raw player
 * or arbitrary MediaSource replacement is exposed. This is not a security
 * boundary against other direct engine API users, or an ABR track resolver.
 *
 * All methods are confined to the player's application looper. Close
 * finishes timeline cancellation, player release and runtime drain before
 * the caller may close its store. Failed close is terminal and rethrown;
 * it never authorizes store close.
 */
@UnstableApi
@SpongeBridgeApi
class SpongePlaybackSession private constructor(
    private val player: ExoPlayer,
    private val runtime: PlaybackBridgeRuntime,
    private val requirements: PlaybackRequirementSet,
    private val authority: String,
    private val manifestKey: String,
) {
    private val closeMutex = Mutex()
    private var prepared = false
    private var closing = false
    private var closeComplete = false
    private var closeFailure: Throwable? = null
    private var timeline: SpongeReserveTimeline? = null

    val currentPosition: Long
        get() { ensureOpen(); return player.currentPosition }
    val playbackState: Int
        get() { ensureOpen(); return player.playbackState }
    val playerError: PlaybackException?
        get() { ensureOpen(); return player.playerError }

    fun prepare() {
        ensureOpen()
        check(!prepared) { "session already prepared" }
        prepared = true
        player.prepare()
    }

    fun seekTo(positionMs: Long) {
        ensureOpen()
        check(prepared) { "session not prepared" }
        require(positionMs >= 0)
        // The Media3 discontinuity listener owns generation invalidation.
        // No automatic reserve replacement is scheduled.
        player.seekTo(positionMs)
    }

    suspend fun fillReserveOnce(targetReserveUs: Long, maxFetchUnits: Int): TimelineReserveResult {
        ensureOpen()
        check(prepared && player.playbackState == Player.STATE_READY) {
            "initial reserve binding requires a ready player"
        }
        val binding = timeline ?: SpongeReserveTimeline(
            player, runtime, requirements, authority, manifestKey,
        ).also { timeline = it }
        return binding.fillOnce(targetReserveUs, maxFetchUnits)
    }

    suspend fun close() {
        checkOwner()
        withContext(NonCancellable) {
            closeMutex.withLock {
                if (closeComplete) return@withLock
                closeFailure?.let { throw it }
                closing = true
                var failure: Throwable? = null
                suspend fun attempt(action: suspend () -> Unit) {
                    try {
                        action()
                    } catch (error: Throwable) {
                        val first = failure
                        if (first == null) failure = error
                        else if (first !== error) first.addSuppressed(error)
                    }
                }
                attempt { timeline?.close() }
                attempt { player.release() }
                attempt { runtime.shutdown() }
                failure?.let {
                    closeFailure = it
                    throw it
                }
                closeComplete = true
            }
        }
    }

    private fun checkOwner() {
        check(Looper.myLooper() == player.applicationLooper) {
            "playback session must run on its application looper"
        }
    }

    private fun ensureOpen() {
        checkOwner()
        check(!closing) { "playback session is closed or closing" }
    }

    companion object {
        /**
         * Validate immutable plan identities before creating a player.
         * The caller still owns runtime shutdown if creation throws.
         */
        fun create(
            context: Context,
            runtime: PlaybackBridgeRuntime,
            requirements: PlaybackRequirementSet,
            authority: String,
            manifestKey: String,
            policy: SpongeLoadErrorHandlingPolicy,
        ): SpongePlaybackSession {
            require(Looper.myLooper() != null) { "session creation requires a looper" }
            require(runtime.plan.mediaAssetId == requirements.mediaAssetId) {
                "requirements belong to another asset"
            }
            require(runtime.plan.resource(manifestKey) is InlinePlaybackResource) {
                "fixed session requires an inline plan manifest"
            }
            val uri = SpongeUris.uri(authority, manifestKey)
            require(SpongeUris.resourceKey(uri, authority) == manifestKey) {
                "manifest URI does not round trip"
            }
            val planned = runtime.plan.resources.asSequence()
                .filterIsInstance<ExtentPlaybackResource>()
                .flatMap { it.units.asSequence() }
                .map { it.extentSpec }
                .filter { it.mediaStartUs != null && it.mediaEndUs != null }
                .map { it.trackId to it.representationId }
                .toSet()
            require(requirements.requiredRepresentations.all { (track, representation) ->
                (track to representation) in planned
            }) { "required timed representation missing from plan" }

            val player = SpongePlayback.createPlayer(context, runtime, authority, policy)
            try {
                check(Looper.myLooper() == player.applicationLooper)
                player.setMediaItem(SpongePlayback.mediaItem(authority, manifestKey))
                player.playWhenReady = false
                return SpongePlaybackSession(player, runtime, requirements, authority, manifestKey)
            } catch (error: Throwable) {
                try { player.release() } catch (cleanup: Throwable) {
                    if (cleanup !== error) error.addSuppressed(cleanup)
                }
                throw error
            }
        }
    }
}
