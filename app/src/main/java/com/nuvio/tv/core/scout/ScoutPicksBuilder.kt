package com.nuvio.tv.core.scout

// Ported from Nuvio KE (github.com/Arshad-Kamal/Nuvio-KE, GPL-3.0).

import com.nuvio.tv.core.tmdb.TmdbService
import com.nuvio.tv.data.remote.api.TmdbApi
import com.nuvio.tv.data.remote.api.TmdbRecommendationResult
import com.nuvio.tv.domain.model.WatchProgress
import com.nuvio.tv.domain.model.WatchedItem
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Builds the Picked for you list (Spec 100) from one profile's history and detail ratings: one TMDB
 * recommendations page per seed (at most [SCOUT_MAX_POSITIVE_SEEDS] + [SCOUT_MAX_NEGATIVE_SEEDS]) plus an
 * IMDb-to-TMDB lookup for each seed TmdbService has not cached and no rating stored the TMDB id of. No key: no request, empty list. A seed whose
 * lookup or page fails is skipped.
 */
@Singleton
class ScoutPicksBuilder @Inject constructor(
    private val tmdbApi: TmdbApi,
    private val tmdbService: TmdbService
) {
    suspend fun build(
        watched: List<WatchedItem>,
        progress: List<WatchProgress>,
        ratings: List<ScoutRatingEntry>,
        language: String,
        now: Long,
        library: List<ScoutLibraryTitle> = emptyList()
    ): List<ScoutPick> {
        val seeds = scoutSeeds(watched, progress, now, ratings, library)
        // Only minuses (a first Not for me): nothing to ask more of, so no request.
        if (seeds.none { it.weight > 0 }) return emptyList()
        val key = tmdbService.apiKey()
        if (key.isBlank()) return emptyList()

        val ratedKeys = scoutRatedKeys(ratings)
        val ids = coroutineScope {
            seeds.map { seed ->
                async {
                    // A rating's stored TMDB id (D6; every rating has one, D7), so only history is looked up here.
                    (seed.tmdbId ?: runCatching { tmdbService.ensureTmdbId(seed.contentId, seed.tv.mediaType()) }
                        .getOrNullUnlessCancelled()?.toIntOrNull())?.let { seed to it }
                }
            }.awaitAll().filterNotNull()
        }.let { found ->
            // A history id the rating did not store (tt1 history of a title rated from a tmdb: page with no IMDb
            // id): once both resolve to one TMDB id, the history seed goes and the rating stands.
            val rated = ratedKeys + found.filter { (seed, _) -> seed.rated }.map { (seed, id) -> scoutKey(id, seed.tv) }
            found.filterNot { (seed, id) -> !seed.rated && scoutKey(id, seed.tv) in rated }
                // Two history ids for one title (tt and tmdb:) ask for its page once and count it once.
                .distinctBy { (seed, id) -> scoutKey(id, seed.tv) }
        }
        val resolved = coroutineScope {
            ids.map { (seed, id) ->
                async {
                    runCatching { recommendations(id, seed.tv, key, language) }
                        .getOrNullUnlessCancelled()?.let { seed to it }
                }
            }.awaitAll().filterNotNull()
        }

        val local = scoutLocalExclusions(watched, progress, tmdbService::cachedTmdbId)
        val exclusions = local.copy(
            keys = local.keys + ratedKeys + ids.map { (seed, id) -> scoutKey(id, seed.tv) },
            titles = local.titles + library.map { scoutTitleKey(it.name, it.tv) }
        )
        // Kable Killers: room for both a Movies and a TV Shows row (up to SCOUT_MAX_PICKS of each).
        val ranked = scoutRank(resolved, exclusions, limit = SCOUT_MAX_PICKS * 3)
        return ranked.filter { !it.tv }.take(SCOUT_MAX_PICKS) + ranked.filter { it.tv }.take(SCOUT_MAX_PICKS)
    }

    /**
     * Kable Killers: general picks for a profile with no history yet (well-liked films and shows people
     * are watching now), so a brand-new profile's row isn't empty. Rated titles stay out.
     */
    suspend fun buildGeneral(ratings: List<ScoutRatingEntry>, language: String): List<ScoutPick> {
        val key = tmdbService.apiKey()
        if (key.isBlank()) return emptyList()
        val rated = scoutRatedKeys(ratings)
        val (movies, shows) = coroutineScope {
            val m = async {
                runCatching { tmdbApi.discoverMovies(key, language, sortBy = "popularity.desc", voteCountGte = 800, voteAverageGte = 7.0) }
                    .getOrNullUnlessCancelled()?.body()?.results.orEmpty()
            }
            val t = async {
                runCatching { tmdbApi.discoverTv(key, language, sortBy = "popularity.desc", voteCountGte = 400, voteAverageGte = 7.2, withoutGenres = "10763|10764|10766|10767") }
                    .getOrNullUnlessCancelled()?.body()?.results.orEmpty()
            }
            m.await() to t.await()
        }
        val merged = buildList {
            val a = movies.iterator(); val b = shows.iterator()
            while (a.hasNext() || b.hasNext()) {
                if (a.hasNext()) add(a.next() to false)
                if (b.hasNext()) add(b.next() to true)
            }
        }
        return merged.mapNotNull { (r, tv) -> r.toScoutPick(tv, reason = "") }
            .filterNot { it.key in rated }
            .distinctBy { it.key }
            .let { all -> all.filter { !it.tv }.take(SCOUT_MAX_PICKS) + all.filter { it.tv }.take(SCOUT_MAX_PICKS) }
    }

    /** Null on a failed request (a missing body, a 401 without a key included). */
    private suspend fun recommendations(id: Int, tv: Boolean, key: String, language: String): List<TmdbRecommendationResult>? {
        val response = if (tv) tmdbApi.getTvRecommendations(id, key, language) else tmdbApi.getMovieRecommendations(id, key, language)
        return response.body()?.results?.filter { it.id > 0 }
    }

    private fun Boolean.mediaType(): String = if (this) "tv" else "movie"
}

/** The value, or null on failure; a cancellation is rethrown so a cancelled build stops. */
internal fun <T> Result<T>.getOrNullUnlessCancelled(): T? {
    val error = exceptionOrNull() ?: return getOrNull()
    if (error is kotlinx.coroutines.CancellationException) throw error
    return null
}

/** A TMDB discover title as a pick (Kable Killers moods, genres and general picks). */
internal fun com.nuvio.tv.data.remote.api.TmdbDiscoverResult.toScoutPick(tv: Boolean, reason: String): ScoutPick? {
    val name = listOf(title, name, originalTitle, originalName).firstOrNull { !it.isNullOrBlank() } ?: return null
    if (id <= 0) return null
    return ScoutPick(
        tmdbId = id,
        tv = tv,
        name = name,
        reason = reason,
        posterPath = posterPath?.takeIf { it.isNotBlank() },
        backdropPath = backdropPath?.takeIf { it.isNotBlank() },
        overview = overview?.takeIf { it.isNotBlank() },
        year = (if (tv) firstAirDate else releaseDate)?.take(4)?.takeIf { it.length == 4 && it.all(Char::isDigit) },
        rating = voteAverage,
        genreIds = genreIds.orEmpty()
    )
}
