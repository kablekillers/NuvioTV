package com.nuvio.tv.core.scout

import android.util.Log
import com.nuvio.tv.core.contentfilter.ContentFilterManager
import com.nuvio.tv.core.profile.ProfileManager
import com.nuvio.tv.data.local.TmdbSettingsDataStore
import com.nuvio.tv.domain.model.CatalogRow
import com.nuvio.tv.domain.model.ContentType
import com.nuvio.tv.domain.model.MetaPreview
import com.nuvio.tv.domain.model.PosterShape
import com.nuvio.tv.domain.repository.WatchProgressRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Kable Killers picks (Scout, ported from Nuvio KE / Nuvio Arc; Kable Killers Mobile calls it the same):
 * the active profile's daily TMDB picks based only on what that profile watched, saved to its
 * Library and rated, as one Home row. Titles watched since the build drop out;
 * the profile's content filters and rating limit apply like any other row.
 */
@OptIn(kotlinx.coroutines.FlowPreview::class)
@Singleton
class ScoutHomeRow @Inject constructor(
    private val repository: ScoutPicksRepository,
    private val watchProgress: WatchProgressRepository,
    private val profileManager: ProfileManager,
    private val tmdbSettings: TmdbSettingsDataStore,
    private val libraryRepository: dagger.Lazy<com.nuvio.tv.domain.repository.LibraryRepository>,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    init {
        instance = this
        // KK fix: build when the profile's history actually arrives (it loads after Home opens, and on
        // customer TVs it's kept on the device), not just once at start. refreshIfDue is a no-op
        // when today's picks exist.
        scope.launch {
            // Picks are built for Home: not while Android has the app running unseen.
            com.nuvio.tv.core.performance.AppForeground.awaitVisible()
            combine(profileManager.activeProfileId, watchProgress.watchedItems, watchProgress.allProgress, libraryTitles()) { id, w, p, l ->
                listOf(id, w.size, p.size, l.size)
            }
                .distinctUntilChanged()
                .debounce(3_000)
                .collect { refresh() }
        }
    }

    /** Builds the active profile's picks when a day has passed since the last try. */
    fun refresh() {
        scope.launch {
            try {
                profileManager.activeProfileReady.first { it }
                val profileId = profileManager.activeProfileId.value
                val watched = watchProgress.watchedItems.first()
                val progress = watchProgress.allProgress.first()
                val library = libraryTitles().first()
                val language = tmdbSettings.settings.value.language.ifBlank { "en" }
                if (profileManager.activeProfileId.value != profileId) return@launch
                repository.refreshIfDue(profileId, watched, progress, language, library = library)
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                ScoutPicksRepository.lastStatus = "failed: ${error.javaClass.simpleName}"
                Log.w(TAG, "Picks not built: ${error.javaClass.simpleName}")
            }
        }
    }

    /** The active profile's Library as seeds (its own Library only; empty until it loads). */
    fun libraryTitles(): Flow<List<ScoutLibraryTitle>> =
        runCatching { libraryRepository.get().libraryItems }.getOrNull()
            ?.map { items ->
                items.filter { it.type.equals("movie", true) || it.type.isTv() }
                    .map { ScoutLibraryTitle(it.id, it.type.isTv(), it.name, it.listedAt) }
            }
            ?.catch { emit(emptyList()) }
            ?.onStart { emit(emptyList()) }
            ?.distinctUntilChanged()
            ?: kotlinx.coroutines.flow.flowOf(emptyList())

    /** The picks still worth showing (unfiltered; Home runs them through the content filter). */
    @OptIn(ExperimentalCoroutinesApi::class)
    val picks: StateFlow<List<ScoutPick>> = profileManager.activeProfileId
        .flatMapLatest { profileId ->
            combine(
                repository.cached(profileId),
                watchProgress.watchedItems,
                watchProgress.allProgress
            ) { picks, watched, progress -> repository.visible(picks, watched, progress) }
        }
        .distinctUntilChanged()
        .stateIn(scope, SharingStarted.Eagerly, emptyList())

    /** Whether the row is switched on for the active profile (on by default). */
    @OptIn(ExperimentalCoroutinesApi::class)
    val enabled: Flow<Boolean> = profileManager.activeProfileId.flatMapLatest { repository.enabled(it) }

    suspend fun setEnabled(on: Boolean) = repository.setEnabled(profileManager.activeProfileId.value, on)

    /**
     * The rows as Home shows them: "Kable Killers - For you - Movies" and "Kable Killers - For you -
     * TV Shows", each left out while it has nothing to show.
     */
    fun rows(): List<CatalogRow> {
        val list = picks.value
        if (list.isEmpty()) return emptyList()
        return listOfNotNull(
            buildRow(list.filter { !it.tv }, tv = false),
            buildRow(list.filter { it.tv }, tv = true),
        )
    }

    private fun buildRow(list: List<ScoutPick>, tv: Boolean): CatalogRow? {
        if (list.isEmpty()) return null
        // Wide cards on Home, like Kable Killers Mobile (the picks page keeps posters).
        val metas = list.map { it.toMetaPreview(wide = true) }
        val shown = ContentFilterManager.instance?.filterItems(metas) ?: metas
        if (shown.isEmpty()) return null
        return CatalogRow(
            addonId = ROW_ADDON_ID,
            addonName = "Kable Killers",
            addonBaseUrl = "",
            catalogId = if (tv) ROW_CATALOG_ID_SHOWS else ROW_CATALOG_ID,
            catalogName = if (tv) ROW_TITLE_SHOWS else ROW_TITLE_MOVIES,
            type = if (tv) ContentType.SERIES else ContentType.MOVIE,
            rawType = if (tv) "series" else "movie",
            items = shown,
            // "See all" opens the Kable Killers picks page (moods, genres, ratings).
            hasMore = true
        )
    }

    companion object {
        private const val TAG = "ScoutHomeRow"
        const val ROW_ADDON_ID = "kk.scout"
        const val ROW_CATALOG_ID = "picked_for_you"
        const val ROW_CATALOG_ID_SHOWS = "picked_for_you_shows"
        const val ROW_TITLE = "Kable Killers - For you"
        const val ROW_TITLE_MOVIES = "Kable Killers - For you - Movies"
        const val ROW_TITLE_SHOWS = "Kable Killers - For you - TV Shows"

        @Volatile
        var instance: ScoutHomeRow? = null
            private set
    }
}

private const val TMDB_IMAGES = "https://image.tmdb.org/t/p/"

/** A pick as a TMDB catalog title (opens like any tmdb: item). */
internal fun ScoutPick.toMetaPreview(wide: Boolean = false): MetaPreview = MetaPreview(
    id = "tmdb:$tmdbId",
    type = if (tv) ContentType.SERIES else ContentType.MOVIE,
    rawType = if (tv) "series" else "movie",
    name = name,
    poster = if (wide && backdropPath != null) TMDB_IMAGES + "w780" + backdropPath
        else posterPath?.let { TMDB_IMAGES + "w500" + it } ?: backdropPath?.let { TMDB_IMAGES + "w780" + it },
    posterShape = if (wide && backdropPath != null) PosterShape.LANDSCAPE else PosterShape.POSTER,
    background = backdropPath?.let { TMDB_IMAGES + "w1280" + it },
    logo = null,
    description = overview,
    releaseInfo = year,
    imdbRating = rating?.toFloat(),
    genres = emptyList()
)
