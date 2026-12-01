package io.github.definitelystable.spongetube.playback.bridge

import android.os.Looper
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import io.github.definitelystable.spongetube.core.engine.PlaybackBridgeRuntime
import io.github.definitelystable.spongetube.core.engine.PlaybackRequirementSet
import io.github.definitelystable.spongetube.core.engine.SpongeBridgeApi

/**
 * M4-A2a: explicit fixed-requirement, single-item VOD binding. The owner
 * must call from a coroutine confined to player.applicationLooper and close
 * before releasing the player or runtime. This does not start playback,
 * install a downloader, schedule reserve passes, or infer ABR requirements.
 * Changes to the media item/timeline/tracks require a fresh binding.
 */
@UnstableApi
@SpongeBridgeApi
internal class SpongeReserveTimeline(
    private val player: Player,
    runtime: PlaybackBridgeRuntime,
    private val requirements: PlaybackRequirementSet,
    authority: String,
    manifestKey: String,
) {
    private val expectedUri = SpongeUris.uri(authority, manifestKey)
    private var detached = false
    private var bindingInvalid = false

    private val passes = TimelineReservePasses(
        checkOwner = ::checkOwner,
        readPositionUs = ::readPositionUs,
        fill = { playhead, target, units ->
            runtime.fillReserveOnce(requirements, playhead, target, units)
        },
        refresh = { runtime.coverageIndex.refresh() },
        readCoverage = { playhead ->
            val snapshot = runtime.coverageIndex.snapshot(requirements, playhead)
            TimelineReserveReading(playhead, snapshot.durableReserveUs, snapshot.durablePlayableEndUs)
        },
    )

    private val listener = object : Player.Listener {
        override fun onPositionDiscontinuity(
            oldPosition: Player.PositionInfo,
            newPosition: Player.PositionInfo,
            reason: Int,
        ) {
            passes.invalidate()
        }

        override fun onEvents(player: Player, events: Player.Events) {
            if (events.contains(Player.EVENT_MEDIA_ITEM_TRANSITION) ||
                events.contains(Player.EVENT_TIMELINE_CHANGED) ||
                events.contains(Player.EVENT_TRACKS_CHANGED) ||
                events.contains(Player.EVENT_PLAYER_ERROR) ||
                (events.contains(Player.EVENT_PLAYBACK_STATE_CHANGED) &&
                    (player.playbackState == Player.STATE_IDLE ||
                        player.playbackState == Player.STATE_ENDED))
            ) {
                bindingInvalid = true
                passes.invalidate()
            }
        }
    }

    init {
        checkOwner()
        require(runtime.plan.mediaAssetId == requirements.mediaAssetId)
        require(runtime.plan.resource(manifestKey) != null)
        readPositionUs()
        player.addListener(listener)
    }

    suspend fun fillOnce(targetReserveUs: Long, maxFetchUnits: Int): TimelineReserveResult =
        passes.fillOnce(targetReserveUs, maxFetchUnits)

    /** Explicitly cancel before a caller-issued seek if it owns that action.
     * Player discontinuity callbacks also invalidate external seek actions.
     */
    fun invalidateBeforeSeek() {
        checkOwner()
        check(!detached)
        passes.invalidate()
    }

    suspend fun close() {
        checkOwner()
        if (!detached) {
            detached = true
            player.removeListener(listener)
        }
        passes.close()
    }

    private fun checkOwner() {
        check(Looper.myLooper() == player.applicationLooper) {
            "timeline reserve must run on the player application looper"
        }
    }

    private fun readPositionUs(): Long {
        checkOwner()
        check(!detached && !bindingInvalid) { "timeline binding must be recreated" }
        check(player.mediaItemCount == 1 &&
            player.currentMediaItem?.localConfiguration?.uri?.toString() == expectedUri) {
            "timeline does not describe the bound Sponge media item"
        }
        check(!player.isPlayingAd && !player.isCurrentMediaItemLive &&
            !player.isCurrentMediaItemDynamic) { "only fixed VOD timelines are supported" }
        check(player.playbackState == Player.STATE_READY ||
            player.playbackState == Player.STATE_BUFFERING) { "player must be prepared" }
        val positionMs = player.currentPosition
        val durationMs = player.duration
        check(durationMs > 0 && positionMs in 0..durationMs &&
            positionMs <= Long.MAX_VALUE / 1_000L) { "invalid media position or duration" }
        return positionMs * 1_000L
    }
}
