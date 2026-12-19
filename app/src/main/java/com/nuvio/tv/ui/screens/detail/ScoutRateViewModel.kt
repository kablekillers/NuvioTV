package com.nuvio.tv.ui.screens.detail

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.nuvio.tv.core.profile.ProfileManager
import com.nuvio.tv.core.scout.ScoutPicksRepository
import com.nuvio.tv.core.scout.ScoutRating
import com.nuvio.tv.core.scout.getOrNullUnlessCancelled
import com.nuvio.tv.core.scout.scoutBaseId
import com.nuvio.tv.core.tmdb.TmdbService
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import javax.inject.Inject

/** The title the detail Rate button is about. */
data class RateTitle(val contentId: String, val imdbId: String?, val tv: Boolean, val name: String)

/**
 * The detail page's Rate button (Scout, ported from Nuvio KE's ScoutRateViewModel, GPL-3.0):
 * Loved / Liked / Not for me steer the profile's own Kable Killers picks.
 */
@HiltViewModel
class ScoutRateViewModel @Inject constructor(
    private val repository: ScoutPicksRepository,
    private val profileManager: ProfileManager,
    private val tmdbService: TmdbService,
) : ViewModel() {

    private val title = MutableStateFlow<RateTitle?>(null)
    private val saves = Mutex()

    /** Shown while the profile's Kable Killers picks are on. */
    @OptIn(ExperimentalCoroutinesApi::class)
    val visible: StateFlow<Boolean> = profileManager.activeProfileId
        .flatMapLatest { repository.enabled(it) }
        .stateIn(viewModelScope, SharingStarted.Eagerly, false)

    @OptIn(ExperimentalCoroutinesApi::class)
    val rating: StateFlow<ScoutRating?> = combine(profileManager.activeProfileId, title) { profileId, title ->
        profileId to title
    }
        .flatMapLatest { (profileId, title) ->
            if (title == null) flowOf(null) else repository.rating(profileId, title.contentId, title.imdbId, title.tv)
        }
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)

    fun bind(contentId: String, imdbId: String?, tv: Boolean, name: String) {
        val imdb = imdbId?.trim()?.takeIf { it.startsWith("tt") }
        title.value = RateTitle(contentId, imdb, tv, name).takeIf { contentId.isNotBlank() }
    }

    /** Saves [choice], or clears the rating when it's null. */
    fun choose(choice: ScoutRating?) {
        val target = title.value ?: return
        val profileId = profileManager.activeProfileId.value
        viewModelScope.launch {
            saves.withLock {
                val local = target.contentId.takeIf { scoutBaseId(it).let { base -> base.isNotEmpty() && base.all(Char::isDigit) } }
                val tmdbId = if (choice == null) null else runCatching {
                    tmdbService.ensureTmdbId(local ?: target.imdbId ?: target.contentId, if (target.tv) "tv" else "movie")
                }.getOrNullUnlessCancelled()?.toIntOrNull()
                repository.setRating(profileId, target.contentId, target.tv, target.name, choice, target.imdbId, tmdbId)
            }
        }
    }
}
