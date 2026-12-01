package io.github.definitelystable.spongetube.playback.bridge

import android.os.Handler
import android.os.Looper
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.platform.io.PlatformTestStorageRegistry
import io.github.definitelystable.spongetube.core.engine.FixtureTransportSession
import io.github.definitelystable.spongetube.core.engine.PlaybackBridgeConfig
import io.github.definitelystable.spongetube.core.engine.PlaybackBridgeEvent
import io.github.definitelystable.spongetube.core.engine.PlaybackBridgeEventKind
import io.github.definitelystable.spongetube.core.engine.PlaybackBridgeRuntime
import io.github.definitelystable.spongetube.core.engine.PlaybackRequirementSet
import io.github.definitelystable.spongetube.core.engine.PlaybackTransportGate
import io.github.definitelystable.spongetube.core.engine.SpongeBridgeApi
import io.github.definitelystable.spongetube.core.storage.ExtentStore
import io.github.definitelystable.spongetube.core.storage.MediaAssetId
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
import org.json.JSONArray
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
        val bridgeEvents = CopyOnWriteArrayList<PlaybackBridgeEvent>()
        val seed = plans.seed(120_000_000L)
        var evidence: JSONObject? = null
        var shutdownComplete = false
        var storeClosed = false
        var primaryFailure: Throwable? = null
        var runtime: PlaybackBridgeRuntime? = null
        var session: SpongePlaybackSession? = null
        val dispatcher = object : CoroutineDispatcher() {
            private val handler = Handler(Looper.getMainLooper())
            override fun dispatch(context: CoroutineContext, block: Runnable) {
                check(handler.post(block))
            }
        }
        try {
            for (unit in seed) {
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
                bridgeEventListener = { bridgeEvents += it },
                fetchEventListener = { events += it },
            )
            runtime = active
            withContext(dispatcher) {
                val requirements = PlaybackRequirementSet(
                    F1FixtureCatalog.ASSET, F1FixtureCatalog.REQUIRED_REPRESENTATIONS,
                )
                val policy = SpongeLoadErrorHandlingPolicy()
                assertTrue(runCatching {
                    SpongePlaybackSession.create(
                        context, active,
                        PlaybackRequirementSet(MediaAssetId("fixture:foreign"), F1FixtureCatalog.REQUIRED_REPRESENTATIONS),
                        AUTHORITY, MANIFEST_KEY, policy,
                    )
                }.exceptionOrNull() is IllegalArgumentException)
                assertTrue(runCatching {
                    SpongePlaybackSession.create(
                        context, active,
                        PlaybackRequirementSet(F1FixtureCatalog.ASSET, mapOf("unknown-track" to "unknown-rep")),
                        AUTHORITY, MANIFEST_KEY, policy,
                    )
                }.exceptionOrNull() is IllegalArgumentException)
                assertTrue(runCatching {
                    SpongePlaybackSession.create(context, active, requirements, AUTHORITY, "missing.mpd", policy)
                }.exceptionOrNull() is IllegalArgumentException)
                assertTrue(bridgeEvents.isEmpty() && events.isEmpty())
                val p = SpongePlaybackSession.create(context, active, requirements, AUTHORITY, MANIFEST_KEY, policy)
                session = p
                assertTrue(runCatching { p.fillReserveOnce(1, 1) }.exceptionOrNull() is IllegalStateException)
                p.prepare()
                awaitReady(p)
                val first = p.fillReserveOnce(1_000_000L, 4) as TimelineReserveResult.Completed
                assertEquals(p.currentPosition * 1_000L, first.plannedAtUs)
                assertEquals(first.plannedAtUs, first.current.playheadUs)
                assertTrue(first.execution.requestedFetchKeys.isEmpty())
                // Exercise Media3's listener, not manual invalidation.
                p.seekTo(30_000L)
                awaitReady(p)
                val second = p.fillReserveOnce(1_000_000L, 4) as TimelineReserveResult.Completed
                assertEquals(p.currentPosition * 1_000L, second.plannedAtUs)
                assertEquals(30_000_000L, second.current.playheadUs)
                assertTrue(second.generation > first.generation)
                assertEquals(first.current.durablePlayableEndUs, second.current.durablePlayableEndUs)
                assertEquals(
                    first.current.durableReserveUs - (second.current.playheadUs - first.current.playheadUs),
                    second.current.durableReserveUs,
                )
                assertTrue(second.execution.requestedFetchKeys.isEmpty())
                evidence = JSONObject().apply {
                    put("schemaVersion", 1)
                    put("beforePlayheadUs", first.current.playheadUs)
                    put("afterPlayheadUs", second.current.playheadUs)
                    put("beforeGeneration", first.generation)
                    put("afterGeneration", second.generation)
                    put("beforeReserveUs", first.current.durableReserveUs)
                    put("afterReserveUs", second.current.durableReserveUs)
                    put("durablePlayableEndUs", second.current.durablePlayableEndUs)
                }
                // Do not wait for this additional seek to settle. Release
                // immediately; runtime must wait for loader IO finalization.
                p.seekTo(60_000L)
                p.close()
                p.close()
                assertTrue(runCatching { p.fillReserveOnce(1, 1) }.exceptionOrNull() is IllegalStateException)
                assertTrue(runCatching { p.seekTo(0) }.exceptionOrNull() is IllegalStateException)
                assertTrue(runCatching { p.prepare() }.exceptionOrNull() is IllegalStateException)
                checkNotNull(evidence).put("sessionIdentityChecksPassed", true)
            }
        } catch (error: Throwable) {
            primaryFailure = error
            throw error
        } finally {
            withContext(NonCancellable) {
                try {
                    // Ownership transfers only on successful creation.
                    // Failed managed close must not authorize store close.
                    val owned = session
                    if (owned != null) {
                        withContext(dispatcher) { owned.close() }
                    } else {
                        runtime?.shutdown()
                    }
                    shutdownComplete = runtime != null
                    store.close()
                    storeClosed = true
                } catch (cleanup: Throwable) {
                    val original = primaryFailure
                    if (original == null) {
                        primaryFailure = cleanup
                        throw cleanup
                    }
                    if (original !== cleanup) original.addSuppressed(cleanup)
                } finally {
                    try {
                        val output = PlatformTestStorageRegistry.getInstance()
                        output.openOutputFile("m4-a2a-evidence/bridge-events.jsonl").bufferedWriter().use { writer ->
                            bridgeEvents.sortedBy(PlaybackBridgeEvent::eventSequence).forEach {
                                writer.write(JSONObject(it.toArtifactMap()).toString())
                                writer.newLine()
                            }
                        }
                        output.openOutputFile("m4-a2a-evidence/fetch-events.json").bufferedWriter().use {
                            it.write(JSONArray(events.map { row -> JSONObject(row) }).toString())
                        }
                        output.openOutputFile("m4-a2a-evidence/shutdown-summary.json").bufferedWriter().use {
                            it.write(JSONObject().apply {
                                put("runtimeShutdownComplete", shutdownComplete)
                                put("storeClosed", storeClosed)
                                put("failureType", primaryFailure?.javaClass?.simpleName ?: JSONObject.NULL)
                            }.toString(2))
                        }
                    } catch (exportError: Throwable) {
                        val original = primaryFailure
                        if (original == null) throw exportError
                        if (original !== exportError) original.addSuppressed(exportError)
                    }
                }
            }
        }

        assertTrue("cached seek must not register any remote owner: $events", events.isEmpty())
        val opened = bridgeEvents.filter { it.event == PlaybackBridgeEventKind.OPEN }.map { it.readId }
        val closed = bridgeEvents.filter { it.event == PlaybackBridgeEventKind.CLOSE }.map { it.readId }
        assertTrue("real local read sessions must be exercised", opened.isNotEmpty())
        assertEquals(opened.size, opened.toSet().size)
        assertEquals(opened.sortedBy { it }, closed.sortedBy { it })
        val reopened = ExtentStore.open(context)
        val reopenedIds = try {
            reopened.committedExtents().map { it.extentId.value }.toSet()
        } finally {
            reopened.close()
        }
        assertEquals(seed.map { it.extentId }.toSet(), reopenedIds)
        val result = checkNotNull(evidence).apply {
            put("runtimeShutdownComplete", shutdownComplete)
            put("storeClosed", storeClosed)
            put("storeReopened", true)
            put("seededExtentCount", seed.size)
            put("reopenedExtentCount", reopenedIds.size)
            put("openedReadSessions", opened.size)
            put("closedReadSessions", closed.size)
            put("remoteOwnerEvents", events.size)
        }
        PlatformTestStorageRegistry.getInstance()
            .openOutputFile("m4-a2a-evidence/cached-seek.json").bufferedWriter().use {
                it.write(result.toString(2))
            }
        check(root.deleteRecursively())
    }

    private suspend fun awaitReady(player: SpongePlaybackSession) {
        withTimeout(60_000L) {
            while (player.playbackState != Player.STATE_READY) {
                check(player.playerError == null) { "player error: ${player.playerError}" }
                delay(20)
            }
        }
        check(player.playerError == null)
    }
}
