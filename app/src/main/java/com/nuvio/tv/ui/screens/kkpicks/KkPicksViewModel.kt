package com.nuvio.tv.ui.screens.kkpicks

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.nuvio.tv.core.contentfilter.ContentFilterManager
import com.nuvio.tv.core.profile.ProfileManager
import com.nuvio.tv.core.scout.KkMood
import com.nuvio.tv.core.scout.KkPicksLists
import com.nuvio.tv.core.scout.KkWatchStats
import com.nuvio.tv.core.scout.ScoutHomeRow
import com.nuvio.tv.core.scout.ScoutPick
import com.nuvio.tv.core.scout.ScoutPicksRepository
import com.nuvio.tv.core.scout.ScoutRating
import com.nuvio.tv.core.scout.ScoutRatingEntry
import com.nuvio.tv.core.scout.kkGenreOrder
import com.nuvio.tv.core.scout.kkWatchStats
import com.nuvio.tv.core.scout.scoutLocalExclusions
import com.nuvio.tv.core.scout.scoutRatedKeys
import com.nuvio.tv.core.scout.toMetaPreview
import com.nuvio.tv.core.tmdb.TmdbService
import com.nuvio.tv.data.local.TmdbSettingsDataStore
import com.nuvio.tv.domain.model.MetaPreview
import com.nuvio.tv.domain.repository.WatchProgressRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

/** One row on the Kable Killers picks page. */
data class KkPicksRow(val key: String, val title: String, val items: List<MetaPreview>)

data class KkPicksUiState(
    val forYou: List<MetaPreview> = emptyList(),
    val forYouIsGeneral: Boolean = false,
    val moods: List<KkPicksRow> = emptyList(),
    val genres: List<KkPicksRow> = emptyList(),
    val hidden: List<ScoutRatingEntry> = emptyList(),
    val stats: KkWatchStats? = null,
    val loading: Boolean = true,
)

/**
 * The Kable Killers picks page ("See all" on the Home row): the profile's own picks, mood lists
 * and genre lists. Mood and genre lists are the same TMDB lists for everyone; each profile sees
 * them without what it already watched, started or rated, so nothing crosses between profiles.
 */
@HiltViewModel
class KkPicksViewModel @Inject constructor(
    private val homeRow: ScoutHomeRow,
    private val repository: ScoutPicksRepository,
    private val lists: KkPicksLists,
    private val watchProgress: WatchProgressRepository,
    private val profileManager: ProfileManager,
    private val tmdbSettings: TmdbSettingsDataStore,
    private val tmdbService: TmdbService,
) : ViewModel() {

    private val rawMoods = MutableStateFlow<List<Pair<KkMood, List<ScoutPick>>>>(emptyList())
    private val rawGenres = MutableStateFlow<List<Pair<String, List<ScoutPick>>>>(emptyList())
    private val loading = MutableStateFlow(true)

    @OptIn(ExperimentalCoroutinesApi::class)
    private val ratings = profileManager.activeProfileId.flatMapLatest { repository.ratings(it) }

    val state: StateFlow<KkPicksUiState> = combine(
        combine(homeRow.picks, rawMoods, rawGenres, loading) { a, b, c, d -> Quad(a, b, c, d) },
        watchProgress.watchedItems,
        watchProgress.allProgress,
        ratings,
    ) { (picks, moods, genres, isLoading), watched, progress, rated ->
        val local = scoutLocalExclusions(watched, progress, tmdbService::cachedTmdbId)
        val ratedKeys = scoutRatedKeys(rated)
        fun shown(list: List<ScoutPick>): List<MetaPreview> {
            val metas = list.filterNot { it.key in ratedKeys || local.blocks(it.tmdbId, it.tv, it.name) }
                .take(ROW_SIZE).map { it.toMetaPreview() }
            return ContentFilterManager.instance?.filterItems(metas) ?: metas
        }
        KkPicksUiState(
            forYou = shown(picks),
            forYouIsGeneral = picks.isNotEmpty() && picks.all { it.reason.isBlank() },
            moods = moods.map { (mood, list) -> KkPicksRow("mood:${mood.name}", mood.title, shown(list)) }.filter { it.items.isNotEmpty() },
            genres = genres.map { (title, list) -> KkPicksRow("genre:$title", "$title for you", shown(list)) }.filter { it.items.isNotEmpty() },
            hidden = rated.filter { it.rating == ScoutRating.NOT_FOR_ME },
            stats = kkWatchStats(watched, progress),
            loading = isLoading,
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), KkPicksUiState())

    init {
        homeRow.refresh()
        viewModelScope.launch {
            val language = tmdbSettings.settings.value.language.ifBlank { "en" }
            // Genres: the ones the profile's own picks lean to first.
            val order = kkGenreOrder(homeRow.picks.value)
            KkMood.entries.forEach { mood ->
                launch {
                    val list = runCatching { lists.mood(mood, language) }.getOrDefault(emptyList())
                    rawMoods.value = (rawMoods.value + (mood to list)).sortedBy { it.first.ordinal }
                }
            }
            order.forEachIndexed { index, genre ->
                launch {
                    val list = runCatching { lists.genre(genre, language) }.getOrDefault(emptyList())
                    rawGenres.value = (rawGenres.value + (genre.title to list))
                        .sortedBy { (title, _) -> order.indexOfFirst { it.title == title } }
                }
            }
        }
        viewModelScope.launch {
            // The rows show as they arrive; the spinner goes once the first ones are in.
            kotlinx.coroutines.delay(2_500)
            loading.value = false
        }
    }

    /** Takes a title off this profile's "Not for me" list, so it can be picked again. */
    fun unhide(entry: ScoutRatingEntry) {
        val profileId = profileManager.activeProfileId.value
        viewModelScope.launch {
            repository.setRating(profileId, entry.contentId, entry.tv, entry.name, null, entry.imdbId, entry.tmdbId)
        }
    }

    private data class Quad<A, B, C, D>(val a: A, val b: B, val c: C, val d: D)

    private companion object {
        const val ROW_SIZE = 20
    }
}
