package com.nuvio.tv.core.scout

import com.nuvio.tv.core.tmdb.TmdbService
import com.nuvio.tv.data.remote.api.TmdbApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Kable Killers picks page moods, the same moods and TMDB queries as Kable Killers Mobile
 * (features/curio/CurioMoodLists.kt). Each mood is a real TMDB list of films and shows.
 */
enum class KkMood(val title: String) {
    FEEL_GOOD("Feel-good"),
    COZY("Cozy"),
    FAMILY("Family"),
    FUNNY("Funny"),
    ROMANTIC("Romantic"),
    MOVING("Moving"),
    THRILLER("Thriller"),
    SCARY("Scary"),
    GRITTY("Gritty"),
    MIND_BENDING("Mind-bending"),
    STRANGE("Strange"),
    HIDDEN_GEMS("Hidden gems"),
    INTERNATIONAL("International"),
    QUICK("Quick watches"),
}

internal data class KkMoodQuery(
    val movieGenres: String?,
    val tvGenres: String?,
    val voteAverageGte: Double,
    val sortBy: String = "popularity.desc",
    val voteCountGte: Int = 100,
    val languages: String? = null,
    val movieWithout: String? = null,
    val tvWithout: String? = null,
    val includeTv: Boolean = true,
)

/** Series genres no mood wants: news, reality, soap and talk shows. */
private const val TV_EXCLUDED_GENRES = "10763|10764|10766|10767"

internal val KkMoodQueries: Map<KkMood, KkMoodQuery> = mapOf(
    KkMood.FEEL_GOOD to KkMoodQuery("35|10751", "35|10751", 6.5,
        movieWithout = "27|53|80|10752|18|9648|10768", tvWithout = "27|80|9648|10759|10765|18|10768|53|16"),
    KkMood.COZY to KkMoodQuery("10751|16|10749", "35|10751", 6.5,
        movieWithout = "27|53|80|10752|10768|9648|28|878", tvWithout = "16|10762|27|80|9648|10759|10765|10768|18|53"),
    KkMood.FUNNY to KkMoodQuery("35", "35", 6.0,
        movieWithout = "27|53|80|10752|10768|18|9648", tvWithout = "16|10762|27|80|9648|10759|10765|10768|18|53"),
    KkMood.ROMANTIC to KkMoodQuery("10749", null, 6.3,
        movieWithout = "27|53|80|10752|10768|28|878|14|10402|9648", includeTv = false),
    KkMood.MOVING to KkMoodQuery("18", "18", 7.2, sortBy = "vote_average.desc",
        movieWithout = "27|53|80|10752|10768|9648|878|14|28|35|10751", tvWithout = "27|80|9648|10759|10765|10768|53|10752|35|10751|16|10762"),
    KkMood.SCARY to KkMoodQuery("27", null, 5.5, movieWithout = "35|10751|16|10749|10402|10770", includeTv = false),
    KkMood.THRILLER to KkMoodQuery("53|80", "80|9648", 6.0,
        movieWithout = "35|10751|16|10749|10402|10770|10752", tvWithout = "35|10751|16|10762|10764|10765|10759"),
    KkMood.GRITTY to KkMoodQuery("80|18", "80|18", 6.5,
        movieWithout = "35|10751|16|10749|10402|10770|14|878", tvWithout = "35|10751|16|10762|10764|10765|10759"),
    KkMood.MIND_BENDING to KkMoodQuery("878|9648", "10765|9648", 6.5,
        movieWithout = "35|10751|16|10749|10402|10770|10752|28|37", tvWithout = "35|10751|16|10762|10764|10759|80|10768"),
    KkMood.STRANGE to KkMoodQuery("14|878|9648", "10765|9648", 6.3,
        movieWithout = "35|10751|16|10749|10402|10752|10770|28", tvWithout = "35|10751|16|10762|10764|10759|80|10768"),
    KkMood.HIDDEN_GEMS to KkMoodQuery(null, null, 7.0, sortBy = "vote_average.desc", voteCountGte = 200),
    KkMood.FAMILY to KkMoodQuery("10751", "10751|10762", 6.3,
        movieWithout = "27|53|80|10752|18|10768|9648", tvWithout = "27|80|9648|10768|53|10752|18"),
    KkMood.INTERNATIONAL to KkMoodQuery(null, null, 6.3, languages = "ja|ko|fr|es|it|de|hi|zh|sv|da"),
    KkMood.QUICK to KkMoodQuery("35|28|12", "35|10759", 6.3),
)

/** TMDB genres the picks page can show a row for (film id, show id, name). */
internal data class KkGenre(val movieId: Int, val tvId: Int?, val title: String)

internal val KkGenres = listOf(
    KkGenre(28, 10759, "Action"),
    KkGenre(35, 35, "Comedy"),
    KkGenre(18, 18, "Drama"),
    KkGenre(878, 10765, "Sci-fi & fantasy"),
    KkGenre(53, null, "Thriller"),
    KkGenre(80, 80, "Crime"),
    KkGenre(27, null, "Horror"),
    KkGenre(10749, null, "Romance"),
    KkGenre(16, 16, "Animation"),
    KkGenre(99, 99, "Documentary"),
    KkGenre(12, null, "Adventure"),
    KkGenre(9648, 9648, "Mystery"),
    KkGenre(10751, 10751, "Family"),
)

/** Genre ids the TV side calls differently, so a show's genres count for the film genre too. */
private val TV_TO_MOVIE_GENRE = mapOf(10759 to 28, 10765 to 878)

/**
 * The [KkGenres] in the order [picks] favour them (most common genre among the profile's own
 * picks first), at most [limit]. With no picks yet, the list's own order.
 */
internal fun kkGenreOrder(picks: List<ScoutPick>, limit: Int = 6): List<KkGenre> {
    val counts = HashMap<Int, Int>()
    picks.forEach { pick ->
        pick.genreIds.map { TV_TO_MOVIE_GENRE[it] ?: it }.distinct().forEach { counts.merge(it, 1, Int::plus) }
    }
    return KkGenres.withIndex()
        .sortedWith(compareByDescending<IndexedValue<KkGenre>> { counts[it.value.movieId] ?: 0 }.thenBy { it.index })
        .map { it.value }
        .take(limit)
}

/**
 * Fetches mood and genre lists from TMDB (shared across profiles: they're the same lists for
 * everyone). What each profile sees is filtered by its own history and ratings on the page.
 */
@Singleton
class KkPicksLists @Inject constructor(
    private val tmdbApi: TmdbApi,
    private val tmdbService: TmdbService,
) {
    private data class Cached(val at: Long, val picks: List<ScoutPick>)
    private val cache = ConcurrentHashMap<String, Cached>()
    private val gate = Semaphore(4)

    suspend fun mood(mood: KkMood, language: String): List<ScoutPick> = cached("mood:${mood.name}:$language") {
        val query = KkMoodQueries[mood] ?: return@cached emptyList()
        val key = tmdbService.apiKey().takeIf { it.isNotBlank() } ?: return@cached emptyList()
        coroutineScope {
            val movies = async {
                gate.withPermit {
                    runCatching {
                        tmdbApi.discoverMovies(
                            key, language, sortBy = query.sortBy, voteCountGte = query.voteCountGte,
                            withGenres = query.movieGenres, voteAverageGte = query.voteAverageGte,
                            withOriginalLanguage = query.languages, withoutGenres = query.movieWithout
                        )
                    }.getOrNullUnlessCancelled()?.body()?.results.orEmpty().mapNotNull { it.toScoutPick(false, mood.title) }
                }
            }
            val shows = async {
                if (!query.includeTv) return@async emptyList()
                gate.withPermit {
                    runCatching {
                        tmdbApi.discoverTv(
                            key, language, sortBy = query.sortBy, voteCountGte = query.voteCountGte,
                            withGenres = query.tvGenres, voteAverageGte = query.voteAverageGte,
                            withOriginalLanguage = query.languages,
                            withoutGenres = listOfNotNull(query.tvWithout, TV_EXCLUDED_GENRES).joinToString("|")
                        )
                    }.getOrNullUnlessCancelled()?.body()?.results.orEmpty().mapNotNull { it.toScoutPick(true, mood.title) }
                }
            }
            interleave(movies.await(), shows.await())
        }
    }

    internal suspend fun genre(genre: KkGenre, language: String): List<ScoutPick> = cached("genre:${genre.movieId}:$language") {
        val key = tmdbService.apiKey().takeIf { it.isNotBlank() } ?: return@cached emptyList()
        coroutineScope {
            val movies = async {
                gate.withPermit {
                    runCatching {
                        tmdbApi.discoverMovies(key, language, sortBy = "popularity.desc", voteCountGte = 300,
                            withGenres = genre.movieId.toString(), voteAverageGte = 6.5)
                    }.getOrNullUnlessCancelled()?.body()?.results.orEmpty().mapNotNull { it.toScoutPick(false, genre.title) }
                }
            }
            val shows = async {
                val tvId = genre.tvId ?: return@async emptyList()
                gate.withPermit {
                    runCatching {
                        tmdbApi.discoverTv(key, language, sortBy = "popularity.desc", voteCountGte = 200,
                            withGenres = tvId.toString(), voteAverageGte = 6.8, withoutGenres = TV_EXCLUDED_GENRES)
                    }.getOrNullUnlessCancelled()?.body()?.results.orEmpty().mapNotNull { it.toScoutPick(true, genre.title) }
                }
            }
            interleave(movies.await(), shows.await())
        }
    }

    private suspend fun cached(key: String, load: suspend () -> List<ScoutPick>): List<ScoutPick> {
        val now = System.currentTimeMillis()
        cache[key]?.takeIf { now - it.at < CACHE_MS }?.let { return it.picks }
        val fresh = load()
        if (fresh.isNotEmpty()) cache[key] = Cached(now, fresh)
        return fresh
    }

    private fun interleave(a: List<ScoutPick>, b: List<ScoutPick>): List<ScoutPick> = buildList {
        val i = a.iterator(); val j = b.iterator()
        while (i.hasNext() || j.hasNext()) {
            if (i.hasNext()) add(i.next())
            if (j.hasNext()) add(j.next())
        }
    }.distinctBy { it.key }

    private companion object {
        const val CACHE_MS = 6L * 60 * 60 * 1000
    }
}

/** Fetches every list in [loaders] a few at a time, keeping their order. */
internal suspend fun <T> loadAll(loaders: List<suspend () -> T>): List<T> = coroutineScope {
    loaders.map { async { it() } }.awaitAll()
}
