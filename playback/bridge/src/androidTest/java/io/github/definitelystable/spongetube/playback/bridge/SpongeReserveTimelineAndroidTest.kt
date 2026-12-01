package io.github.definitelystable.spongetube.playback.bridge

import android.os.Handler
import android.os.Looper
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.platform.io.PlatformTestStorageRegistry
import io.github.definitelystable.spongetube.core.engine.FixtureTransportSession
import io.github.definitelystable.spongetube.core.engine.PlaybackBridgeConfig
import io.github.definitelystable.spongetube.core.engine.PlaybackBridgeRuntime
import io.github.definitelystable.spongetube.core.engine.PlaybackRequirementSet
import io.github.definitelystable.spongetube.core.engine.PlaybackTransportGate
import io.github.definitelystable.spongetube.core.engine.SpongeBridgeApi
import io.github.definitelystable.spongetube.core.storage.ExtentStore
import io.github.definitelystable.spongetube.testsupport.fixture.f1.F1FixtureAssets
import io.github.definitelystable.spongetube.testsupport.fixture.f1.F1FixtureCatalog
import io.github.definitelystable.spongetube.testsupport.playback.f1.F1PlaybackPlanFactory
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Real paused Media3 VOD, cached seek, no remote owner allowed. */
@RunWith(AndroidJUnit4::class)
@UnstableApi
@OptIn(SpongeBridgeApi::class)
class SpongeReserveTimelineAndroidTest {
    @Test
    fun cachedSeekRebasesReserveFromActualPlayerPosition() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val root = File(context.filesDir, "sponge")
        check(root.deleteRecursively())
        val fixture = F1FixtureAssets(context.assets)
        val plans = F1PlaybackPlanFactory(fixture)
        val store = ExtentStore.open(context)
        val events = CopyOnWriteArrayList<Map<String, Any?>>()
        var runtime: PlaybackBridgeRuntime? = null
        var player: ExoPlayer? = null
        var binding: SpongeReserveTimeline? = null
        val dispatcher = object : CoroutineDispatcher() {
            private val handler = Handler(Looper.getMainLooper())
            override fun dispatch(context: CoroutineContext, block: Runnable) {
                check(handler.post(block))
            }
        }
        try {
            for (unit in plans.seed(120_000_000L)) {
                val bytes = fixture.verifiedBytes(unit.resourcePath)
                store.writeExtent(unit.toExtentSpec()) { write(bytes) }
            }
            val active = PlaybackBridgeRuntime.open(
                store = store,
                plan = plans.plan(),
                transport = FixtureTransportSession("http://127.0.0.1:1"),
                config = PlaybackBridgeConfig(
                    sessionId = "m4-a2a-cached-seek",
                    transportGate = PlaybackTransportGate { _, _ ->
                        error("cached timeline case must not reach remote transport")
                    },
                ),
                fetchEventListener = { events += it },
            )
            runtime = active
            withContext(dispatcher) {
                val p = SpongePlayback.createPlayer(context, active, AUTHORITY, SpongeLoadErrorHandlingPolicy())
                player = p
                p.setMediaItem(SpongePlayback.mediaItem(AUTHORITY, MANIFEST_KEY))
                p.playWhenReady = false
                p.prepare()
                awaitReady(p)
                val timeline = SpongeReserveTimeline(
                    p, active,
                    PlaybackRequirementSet(F1FixtureCatalog.ASSET, F1FixtureCatalog.REQUIRED_REPRESENTATIONS),
                    AUTHORITY, MANIFEST_KEY,
                )
                binding = timeline
                val first = timeline.fillOnce(1_000_000L, 4) as TimelineReserveResult.Completed
                assertEquals(p.currentPosition * 1_000L, first.plannedAtUs)
                assertEquals(first.plannedAtUs, first.current.playheadUs)
                assertTrue(first.execution.requestedFetchKeys.isEmpty())
                // Exercise Media3's listener, not manual invalidation.
                p.seekTo(30_000L)
                awaitReady(p)
                val second = timeline.fillOnce(1_000_000L, 4) as TimelineReserveResult.Completed
                assertEquals(p.currentPosition * 1_000L, second.plannedAtUs)
                assertEquals(30_000_000L, second.current.playheadUs)
                assertTrue(second.generation > first.generation)
                assertEquals(first.current.durablePlayableEndUs, second.current.durablePlayableEndUs)
                assertEquals(
                    first.current.durableReserveUs - (second.current.playheadUs - first.current.playheadUs),
                    second.current.durableReserveUs,
                )
                assertTrue(second.execution.requestedFetchKeys.isEmpty())
                timeline.close()
                assertTrue(runCatching { timeline.fillOnce(1, 1) }.exceptionOrNull() is IllegalStateException)
                val evidence = JSONObject().apply {
                    put("schemaVersion", 1)
                    put("beforePlayheadUs", first.current.playheadUs)
                    put("afterPlayheadUs", second.current.playheadUs)
                    put("beforeGeneration", first.generation)
                    put("afterGeneration", second.generation)
                    put("beforeReserveUs", first.current.durableReserveUs)
                    put("afterReserveUs", second.current.durableReserveUs)
                    put("durablePlayableEndUs", second.current.durablePlayableEndUs)
                }
                PlatformTestStorageRegistry.getInstance()
                    .openOutputFile("m4-a2a-evidence/cached-seek.json").bufferedWriter().use {
                        it.write(evidence.toString(2))
                    }
            }
        } finally {
            withContext(NonCancellable) {
                try {
                    withContext(dispatcher) {
                        try { binding?.close() } finally { player?.release() }
                    }
                } finally {
                    try { runtime?.shutdown() } finally { store.close() }
                }
                root.deleteRecursively()
            }
        }
        assertTrue("cached seek must not register any remote owner: $events", events.isEmpty())
    }

    private suspend fun awaitReady(player: Player) {
        withTimeout(60_000L) {
            while (player.playbackState != Player.STATE_READY) {
                check(player.playerError == null) { "player error: ${player.playerError}" }
                delay(20)
            }
        }
        check(player.playerError == null)
    }
}
