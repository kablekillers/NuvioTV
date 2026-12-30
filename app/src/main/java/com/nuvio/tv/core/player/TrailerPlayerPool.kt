package com.nuvio.tv.core.player

import android.content.Context
import android.util.Log
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector
import androidx.media3.exoplayer.upstream.DefaultAllocator
import androidx.media3.exoplayer.upstream.DefaultBandwidthMeter
import com.nuvio.tv.data.local.PlayerSettingsDataStore
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.first

/**
 * Application-scoped singleton that holds a single ExoPlayer instance dedicated to
 * trailer/preview playback on the home screen.
 *
 * Creating and tearing down ExoPlayer for every poster focus is extremely expensive
 * (codec init, hardware decoder allocation). This pool keeps one instance alive and
 * reuses it across focus changes. The player is stopped and cleared between uses but
 * never released until the process dies or [release] is explicitly called.
 *
 * When the full-screen player needs hardware decoders, call [yield] to free
 * codec resources without destroying the instance. Call [reclaim] when returning to
 * the home screen to lazily rebuild if needed.
 */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
@Singleton
class TrailerPlayerPool @Inject constructor(
    @ApplicationContext private val context: Context,
    private val playerSettingsDataStore: PlayerSettingsDataStore
) {
    companion object {
        private const val TAG = "TrailerPlayerPool"
    }

    private var _player: ExoPlayer? = null
    private val yielded = AtomicBoolean(false)
    /**
     * Full-screen players currently open. While any is, trailers get no player at all: TV boxes
     * (Realtek, Amlogic) have very few hardware video decoders, and a trailer preview starting
     * behind the player (the details page under it, or an old player screen still closing when
     * the next episode opens) took the decoder, so the episode went black after a few seconds
     * with its sound still playing.
     */
    private val playerHolds = java.util.concurrent.atomic.AtomicInteger(0)
    private val postPlayLent = AtomicBoolean(false)
    private val released = AtomicBoolean(false)

    /** Nuvio KE port (card trailer preview): asks for a quick start; KK's buffers already start at 1 s. */
    @Volatile
    var quickStart: Boolean = false

    @Volatile
    private var cachedForceNative: Boolean = false

    init {
        Thread {
            try {
                cachedForceNative = kotlinx.coroutines.runBlocking(kotlinx.coroutines.Dispatchers.IO) {
                    playerSettingsDataStore.nuvioPerformanceModeEnabled.first()
                }
            } catch (_: Exception) {
                cachedForceNative = false
            }
        }.start()
    }

    /**
     * Returns the shared trailer ExoPlayer, creating it lazily if needed.
     * Returns null only if [release] was called (process shutdown).
     */
    fun acquire(): ExoPlayer? {
        if (released.get()) return null
        if (playerHolds.get() > 0) {
            Log.d(TAG, "Trailer asked for while a full-screen player is open; none given")
            return null
        }
        if (yielded.get()) {
            // Reclaim was not called yet but someone wants the player — rebuild.
            reclaim()
        }
        return _player ?: createPlayer().also { _player = it }
    }

    /**
     * Stops playback and clears media but keeps the instance alive for reuse.
     * Call this when the trailer is no longer visible (poster lost focus, screen change).
     */
    fun stop() {
        _player?.let { player ->
            runCatching {
                player.playWhenReady = false
                player.stop()
                player.clearMediaItems()
            }
        }
    }

    /**
     * Releases codec resources so the detail-screen player can claim hardware decoders.
     * The ExoPlayer instance is released here; [reclaim] will create a fresh one.
     */
    fun yield() {
        playerHolds.incrementAndGet()
        if (yielded.compareAndSet(false, true) || _player != null) {
            yielded.set(true)
            Log.d(TAG, "Yielding trailer player for detail playback")
            _player?.let { player ->
                runCatching { player.stop() }
                runCatching { player.clearMediaItems() }
                runCatching { player.release() }
            }
            _player = null
        }
    }

    /**
     * Re-creates the player after a [yield]. Safe to call multiple times.
     */
    fun reclaim() {
        if (released.get()) return
        // One full-screen player closed; trailers come back once none is open.
        if (playerHolds.updateAndGet { (it - 1).coerceAtLeast(0) } > 0) return
        postPlayLent.set(false)
        if (yielded.compareAndSet(true, false)) {
            Log.d(TAG, "Reclaiming trailer player")
            // Player will be lazily created on next acquire()
        }
    }

    /** The end-of-episode screen plays a trailer itself (the main video is already let go). */
    fun lendForPostPlay() {
        if (postPlayLent.compareAndSet(false, true)) {
            playerHolds.updateAndGet { (it - 1).coerceAtLeast(0) }
            yielded.set(false)
        }
    }

    /** The end-of-episode trailer is done: back to no trailers while the player is open. */
    fun endPostPlay() {
        if (postPlayLent.compareAndSet(true, false)) {
            stop()
            playerHolds.incrementAndGet()
            yielded.set(true)
            _player?.let { player ->
                runCatching { player.release() }
            }
            _player = null
        }
    }

    /**
     * Permanently releases the player. Called on process death / Application.onTerminate.
     */
    fun release() {
        if (released.compareAndSet(false, true)) {
            _player?.let { player ->
                runCatching { player.stop() }
                runCatching { player.clearMediaItems() }
                runCatching { player.release() }
            }
            _player = null
        }
    }

    private fun createPlayer(): ExoPlayer {
        val forceNative = cachedForceNative
        Log.d(TAG, "Creating shared trailer ExoPlayer instance with forceNativeAllocation = $forceNative")
        val loadControlBuilder = DefaultLoadControl.Builder()
            .setBufferDurationsMs(
                /* minBufferMs = */ 5_000,
                /* maxBufferMs = */ 15_000,
                /* bufferForPlaybackMs = */ 1_000,
                /* bufferForPlaybackAfterRebufferMs = */ 2_000
            )
            .setTargetBufferBytes(8 * 1024 * 1024)
            .setPrioritizeTimeOverSizeThresholds(false)
        if (forceNative) {
            val allocator = DefaultAllocator(
                /* trimOnReset = */ true,
                /* individualAllocationSize = */ 65536,
                /* initialAllocationCount = */ 0,
                /* forceNativeAllocation = */ true
            )
            loadControlBuilder.setAllocator(allocator)
        }
        val loadControl = loadControlBuilder.build()
        val trackSelector = DefaultTrackSelector(context).apply {
            setParameters(
                buildUponParameters()
                    // Preview-only limits; the full-screen player's settings are separate.
                    .setMaxVideoSize(1280, 720)
                    .setMaxVideoBitrate(2_500_000)
                    .setForceHighestSupportedBitrate(false)
            )
        }
        return ExoPlayer.Builder(context)
            .setLoadControl(loadControl)
            .setTrackSelector(trackSelector)
            .setBandwidthMeter(
                DefaultBandwidthMeter.Builder(context)
                    .build()
            )
            .setVideoChangeFrameRateStrategy(C.VIDEO_CHANGE_FRAME_RATE_STRATEGY_ONLY_IF_SEAMLESS)
            .build()
            .apply {
                repeatMode = Player.REPEAT_MODE_OFF
            }
    }
}
