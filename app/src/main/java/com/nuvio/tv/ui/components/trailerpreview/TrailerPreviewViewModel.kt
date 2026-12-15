package com.nuvio.tv.ui.components.trailerpreview

// Ported from Nuvio KE (github.com/Arshad-Kamal/Nuvio-KE, Spec 96/123 card trailer preview, GPL-3.0),
// with Kable Killers' trailer lookup (the same one Home's trailers use) and its own on/off + delay setting.

import android.content.Context
import android.os.SystemClock
import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.nuvio.tv.core.tmdb.TmdbService
import com.nuvio.tv.data.trailer.TrailerService
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import javax.inject.Inject

/** Settings › Layout › Trailer preview: on/off and the wait before a focused poster plays (this TV). */
object TrailerPreviewSettings {
    private const val PREFS = "kk_trailer_preview"
    const val MIN_DELAY_S = 1
    const val MAX_DELAY_S = 10
    const val DEFAULT_DELAY_S = 3

    private val _enabled = MutableStateFlow(true)
    val enabled: StateFlow<Boolean> = _enabled.asStateFlow()
    private val _delaySeconds = MutableStateFlow(DEFAULT_DELAY_S)
    val delaySeconds: StateFlow<Int> = _delaySeconds.asStateFlow()

    @Volatile
    private var loaded = false

    /** The last steps a preview reached, newest last (shown in Settings › About › Build, for testing). */
    private val history = ArrayDeque<String>()

    val lastEvent: String
        get() = synchronized(history) { if (history.isEmpty()) "nothing yet" else history.joinToString(" › ") }

    fun note(step: String) {
        synchronized(history) {
            history.addLast(step)
            while (history.size > 6) history.removeFirst()
        }
    }

    fun load(context: Context) {
        if (loaded) return
        val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        _enabled.value = prefs.getBoolean(enabledKey(context), defaultOn(context))
        _delaySeconds.value = prefs.getInt("delay_s", DEFAULT_DELAY_S).coerceIn(MIN_DELAY_S, MAX_DELAY_S)
        loaded = true
    }

    fun setEnabled(context: Context, on: Boolean) {
        _enabled.value = on
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(enabledKey(context), on).apply()
    }

    /**
     * 2 GB boxes (onn 4K, Fire TV Sticks) start with previews off: a second video growing out of
     * the poster over the menus is the heaviest drawing the app does outside the player, and on
     * the onn it froze the graphics chip ("stuck fence, GPU hang"). Turning it on in Settings
     * still works there; it's kept under its own name so the old "on" from before this change
     * doesn't count as a choice.
     */
    private fun defaultOn(context: Context) = !com.nuvio.tv.core.performance.DeviceClass.isLowMemory(context)

    private fun enabledKey(context: Context) =
        if (com.nuvio.tv.core.performance.DeviceClass.isLowMemory(context)) "enabled_low_memory" else "enabled"

    fun setDelaySeconds(context: Context, seconds: Int) {
        val value = seconds.coerceIn(MIN_DELAY_S, MAX_DELAY_S)
        _delaySeconds.value = value
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putInt("delay_s", value).apply()
    }
}

@HiltViewModel
class TrailerPreviewViewModel @Inject constructor(
    @ApplicationContext context: Context,
    private val trailerService: TrailerService,
    private val tmdbService: TmdbService,
) : ViewModel() {

    init {
        TrailerPreviewSettings.load(context)
    }

    /** "In the card" previews are on (KE's D7 mode choice, here a plain switch). */
    val cardModeEnabled: StateFlow<Boolean> = TrailerPreviewSettings.enabled

    // The card is always muted, the panel always has sound (D11).
    val machine = TrailerPreviewMachine(
        scope = viewModelScope,
        now = SystemClock::elapsedRealtime,
        delayMs = { TrailerPreviewSettings.delaySeconds.value * 1_000L },
        trace = ::logTiming,
        resolve = ::resolve
    )

    private fun logTiming(event: TrailerPreviewEvent) {
        val line = trailerPreviewTimingLine(event)
        // The item's last characters stay visible, so a card re-armed for different ids shows up.
        val id = (event as? TrailerPreviewEvent.Armed)?.itemId?.takeLast(4)?.let { " …$it" }.orEmpty()
        TrailerPreviewSettings.note(line.substringBefore(" tmdb:").substringBefore(" tt") + id)
        Log.d(TIMING_TAG, "+${event.sinceArmMs} ms $line")
    }

    /**
     * Lookups in flight, by card. Kable Killers: a lookup keeps running after the preview stops
     * waiting for it (or the viewer moves on), so it finishes and is cached; coming back to that
     * poster then plays at once instead of starting the slow lookup over.
     */
    private val inFlight = java.util.concurrent.ConcurrentHashMap<String, kotlinx.coroutines.Deferred<TrailerPreviewSource?>>()

    private suspend fun resolve(candidate: TrailerPreviewCandidate): TrailerPreviewSource? {
        val lookup = inFlight[candidate.key]?.takeIf { it.isActive }
            ?: viewModelScope.async(Dispatchers.IO) {
                // Found trailers are cached by the trailer lookup itself.
                runCatching { resolveTrailerPreviewSource(trailerService, tmdbService, candidate) }.getOrNull()
            }.also { job ->
                inFlight[candidate.key] = job
                job.invokeOnCompletion { inFlight.remove(candidate.key, job) }
            }
        val found = kotlinx.coroutines.withTimeoutOrNull(RESOLVE_WAIT_MS) { lookup.await() }
        TrailerPreviewSettings.note(
            when {
                found == null -> "no trailer found"
                "imdb" in found.videoUrl || "media-amazon" in found.videoUrl -> "found on IMDb"
                else -> "found on YouTube"
            }
        )
        return found
    }
}

private const val TAG = "TrailerPreview"
/** How long a focused poster waits for its trailer lookup before giving up this time. */
private const val RESOLVE_WAIT_MS = 30_000L
private const val TIMING_TAG = "TrailerPreviewTiming"

internal fun trailerPreviewTimingLine(event: TrailerPreviewEvent): String = when (event) {
    is TrailerPreviewEvent.Armed -> "${if (event.rearm) "re-arm (resume)" else "arm (focus)"} ${event.itemId}"
    is TrailerPreviewEvent.ResolveStarted -> "resolve start"
    is TrailerPreviewEvent.Resolved -> "resolve end ${if (event.found) "found" else "none"} in ${event.durationMs} ms"
    is TrailerPreviewEvent.Prepared -> "prepared (loading)"
    is TrailerPreviewEvent.DwellEnded -> "dwell end"
    is TrailerPreviewEvent.FirstFrame -> if (event.hidden) "first frame (hidden)" else "first frame (card)"
    is TrailerPreviewEvent.Playing -> "playing"
    is TrailerPreviewEvent.Shown -> "shown"
    is TrailerPreviewEvent.Panel -> "panel"
    is TrailerPreviewEvent.Aborted -> "aborted while ${event.phase.name.lowercase()}"
    is TrailerPreviewEvent.ShapeSample -> "shape sample"
    is TrailerPreviewEvent.ShapeDecided -> "shape ${event.shape.aspect}"
}

/** Home's order: the TMDB lookup by title/year/id, then the item's first YouTube id. */
internal suspend fun resolveTrailerPreviewSource(
    trailerService: TrailerService,
    tmdbService: TmdbService,
    candidate: TrailerPreviewCandidate
): TrailerPreviewSource? = try {
    val year = candidate.releaseInfo?.let { Regex("""\b(19|20)\d{2}\b""").find(it)?.value }
    val tmdbId = runCatching { tmdbService.ensureTmdbId(candidate.itemId, candidate.apiType) }.getOrNull()
    val source = trailerService.getTrailerPlaybackSource(
        title = candidate.title,
        year = year,
        tmdbId = tmdbId,
        type = candidate.apiType
    )?.takeUnless { it.videoUrl.isBlank() }
        ?: candidate.fallbackYtId?.let { ytId ->
            trailerService.getTrailerPlaybackSourceFromYouTubeUrl(
                youtubeUrl = "https://www.youtube.com/watch?v=$ytId",
                title = candidate.title,
                year = year
            )
        }?.takeUnless { it.videoUrl.isBlank() }
    source?.let { TrailerPreviewSource(it.videoUrl, it.audioUrl?.takeUnless(String::isBlank)) }
} catch (e: CancellationException) {
    throw e
} catch (e: Exception) {
    Log.w(TAG, "Trailer lookup failed: ${e.javaClass.simpleName}")
    null
}
