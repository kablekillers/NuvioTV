package com.nuvio.tv.ui.screens.player

import android.util.Log
import com.nuvio.tv.R
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

private const val MAX_SOURCE_FALLBACKS = 3
private const val SOURCE_SEARCH_WAIT_MS = 15_000L
private const val SOURCE_SEARCH_POLL_MS = 500L

/**
 * Last step before a playback error: quietly play the next source from the same list the Sources
 * panel shows, up to [MAX_SOURCE_FALLBACKS] times, after the engine switch, retries and server
 * fallback have had their turn.
 *
 * Kable Killers: also when a movie or episode dies part-way through (it carries on from where it
 * stopped). With "Best tested link" auto-play, only links that passed the background test (or are
 * cached on debrid) are switched to, best first.
 *
 * Returns true when a fallback was started and the error must not be shown.
 */
internal fun PlayerRuntimeController.tryNextSourceFallback(): Boolean {
    // Mid-play: movies and episodes only (live channels have their own reconnect).
    if (hasRenderedFirstFrame && com.nuvio.tv.ui.screens.stream.LiveLinkChecker.appliesTo(contentType)) return false
    if (sourceFallbackJob?.isActive == true) return true
    if (sourceFallbackAttempts >= MAX_SOURCE_FALLBACKS) return false
    val failedUrl = currentStreamUrl
    if (failedUrl.isBlank()) return false
    sourceFallbackTriedUrls += failedUrl

    sourceFallbackJob = scope.launch {
        showRecoveryOverlay()
        // Reuses the Sources panel search, so results already found are used right away.
        loadSourceStreams(forceRefresh = false)
        bestTestedFallbackPrepare()
        var waited = 0L
        var next = nextFallbackCandidate()
        while (next == null && waited < SOURCE_SEARCH_WAIT_MS) {
            if (!_uiState.value.isLoadingSourceStreams && _uiState.value.sourceAllStreams.isNotEmpty() &&
                // Best tested link: also give the background link tests a chance to finish.
                (streamAutoPlayModeSetting != com.nuvio.tv.data.local.StreamAutoPlayMode.BEST_TESTED ||
                    !com.nuvio.tv.ui.screens.stream.VodLinkChecker.isBusy())
            ) break
            delay(SOURCE_SEARCH_POLL_MS)
            waited += SOURCE_SEARCH_POLL_MS
            next = nextFallbackCandidate()
        }
        next = next ?: nextFallbackCandidate()
        if (next == null) {
            _uiState.update {
                it.copy(
                    error = context.getString(R.string.player_error_play_stream_failed),
                    isBuffering = false,
                    showLoadingOverlay = false,
                    showPauseOverlay = false
                )
            }
            return@launch
        }
        sourceFallbackAttempts++
        next.getStreamUrl()?.let { sourceFallbackTriedUrls += it }
        Log.i(PlayerRuntimeController.TAG, "Source failed to start, trying ${next.addonName}")
        _uiState.update {
            it.copy(loadingMessage = context.getString(R.string.player_source_fallback_trying, next.addonName))
        }
        switchToSourceStream(next)
    }
    return true
}

private fun PlayerRuntimeController.bestTestedFallbackPrepare() {
    if (streamAutoPlayModeSetting != com.nuvio.tv.data.local.StreamAutoPlayMode.BEST_TESTED) return
    com.nuvio.tv.core.player.BestLinkPicker.viewing = contentId to title
    com.nuvio.tv.ui.screens.stream.VodLinkChecker.preferFullHd = true
}

private fun PlayerRuntimeController.nextFallbackCandidate(): com.nuvio.tv.domain.model.Stream? {
    val all = _uiState.value.sourceAllStreams
    if (streamAutoPlayModeSetting == com.nuvio.tv.data.local.StreamAutoPlayMode.BEST_TESTED) {
        // Tested links only, best first; keep testing the rest in the background.
        if (all.isNotEmpty()) com.nuvio.tv.ui.screens.stream.VodLinkChecker.check(all)
        return com.nuvio.tv.core.player.StreamAutoPlaySelector.bestTestedOrder(all).firstOrNull { stream ->
            val url = stream.getStreamUrl()
            (url == null || url !in sourceFallbackTriedUrls) && url != currentStreamUrl
        }
    }
    return nextListFallbackCandidate()
}

private fun PlayerRuntimeController.nextListFallbackCandidate() =
    _uiState.value.sourceAllStreams.firstOrNull { stream ->
        val url = stream.getStreamUrl()
        // Links still to be resolved (debrid, server, YouTube) have no URL yet; switchToSourceStream resolves them.
        url == null || url !in sourceFallbackTriedUrls
    }?.takeIf { it.getStreamUrl() != currentStreamUrl }

/** A fresh, healthy start clears the fallback budget for the next title. */
internal fun PlayerRuntimeController.resetSourceFallbackState() {
    sourceFallbackAttempts = 0
    sourceFallbackTriedUrls.clear()
    sourceFallbackJob?.cancel()
    sourceFallbackJob = null
}
