package com.nuvio.tv.core.contentfilter

import android.content.Context
import android.util.Log
import com.nuvio.tv.BuildConfig
import com.nuvio.tv.core.profile.ProfileManager
import com.nuvio.tv.core.tmdb.TmdbService
import com.nuvio.tv.domain.contentfilter.BuiltInPacks
import com.nuvio.tv.domain.contentfilter.ContentFilter
import com.nuvio.tv.domain.contentfilter.FilterPack
import com.nuvio.tv.domain.contentfilter.FilterSubject
import com.nuvio.tv.domain.contentfilter.PackWord
import com.nuvio.tv.domain.contentfilter.TitleTags
import com.nuvio.tv.domain.model.CatalogRow
import com.nuvio.tv.domain.model.ContentType
import com.nuvio.tv.domain.model.Meta
import com.nuvio.tv.domain.model.MetaPreview
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The active profile's content filter (Nuvio KE port, see [ContentFilterSettings]).
 *
 * Judging is synchronous and cheap: a title's own name, description and genres are matched at once;
 * its TMDB facts (genres, keywords, adult flag, US rating) come from a cache filled in the background.
 * Like KE, a title that still waits for those facts is hidden ("fail closed") while a filter that
 * needs them is on, then shows once they arrive and [changes] ticks. Only movies and series are
 * judged: Live TV, sports, music and YouTube items always pass.
 */
@Singleton
class ContentFilterManager @Inject constructor(
    @ApplicationContext private val context: Context,
    private val profileManager: ProfileManager,
    private val tmdbService: TmdbService,
    private val okHttpClient: OkHttpClient,
) {
    /** One profile's compiled filter. */
    class Active(val limit: RatingLimit?, val filter: ContentFilter?, val needsTags: Boolean)

    enum class Verdict { SHOW, HIDE, UNDECIDED }

    /** [transient]: the lookup failed (network); kept briefly, never saved, then tried again. */
    private class TagEntry(val tags: TitleTags?, val fetchedAtMs: Long, val transient: Boolean = false)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val store = ContentFilterStore(context)
    private val builtInPacks: List<FilterPack> by lazy {
        runCatching {
            BuiltInPacks.parse(context.assets.open(BuiltInPacks.ASSET_NAME).bufferedReader().use { it.readText() })
        }.onFailure { Log.e(TAG, "content_filter_packs.json unreadable", it) }.getOrDefault(emptyList())
    }

    private val _filters = MutableStateFlow(store.readAll())
    val filters: StateFlow<Map<Int, ProfileContentFilter>> = _filters.asStateFlow()

    private val _changes = MutableStateFlow(0L)

    /** Ticks when the active filter changes or new TMDB facts arrive: lists should judge again. */
    val changes: StateFlow<Long> = _changes.asStateFlow()

    val active: StateFlow<Active?> = combine(profileManager.activeProfileId, _filters) { id, all ->
        compile(all[id])
    }.stateIn(scope, SharingStarted.Eagerly, compile(_filters.value[profileManager.activeProfileId.value]))

    private val tagCache = ConcurrentHashMap<String, TagEntry>()
    private val pending = ConcurrentHashMap.newKeySet<String>()
    private val queue = Channel<Pair<String, MetaRef>>(capacity = Channel.UNLIMITED)
    private val diskMutex = Mutex()
    private var saveJob: Job? = null
    private var tickJob: Job? = null

    /** What a lookup needs about a title. */
    private data class MetaRef(val id: String, val type: ContentType, val imdbId: String?)

    init {
        instance = this
        scope.launch { loadDisk() }
        repeat(WORKERS) {
            scope.launch {
                for ((key, ref) in queue) {
                    val result = runCatching { fetchTags(ref) }
                    tagCache[key] = TagEntry(result.getOrNull(), System.currentTimeMillis(), transient = result.isFailure)
                    pending.remove(key)
                    scheduleTick()
                    scheduleSave()
                }
            }
        }
        scope.launch { active.collect { bump() } }
    }

    // ---------------------------------------------------------------- settings

    fun filterFor(profileId: Int): ProfileContentFilter = _filters.value[profileId] ?: ProfileContentFilter()

    fun update(profileId: Int, transform: (ProfileContentFilter) -> ProfileContentFilter) {
        val next = _filters.value.toMutableMap()
        next[profileId] = transform(filterFor(profileId))
        _filters.value = next
        store.writeAll(next)
    }

    fun hasParentalPin(): Boolean = store.hasPin()
    fun checkParentalPin(pin: String): Boolean = store.checkPin(pin)
    fun setParentalPin(pin: String?) = store.setPin(pin)

    // ---------------------------------------------------------------- judging

    fun verdict(item: MetaPreview): Verdict =
        verdict(item.id, item.type, item.imdbId, item.name, item.description, item.genres, item.ageRating)

    /** [item] as lists should show it: hidden (and looked up) unless clearly allowed. */
    fun allows(item: MetaPreview): Boolean = verdict(item) == Verdict.SHOW

    fun filterRow(row: CatalogRow): CatalogRow {
        if (active.value == null) return row
        val kept = row.items.filter(::allows)
        return if (kept.size == row.items.size) row else row.copy(items = kept)
    }

    /**
     * For lists of things the profile already watched (Continue Watching, library): hides only
     * titles known to break the filter; still-unknown ones stay (they are looked up, and [changes]
     * ticks when a hit is found).
     */
    fun allowsWatched(id: String, type: String, name: String, genres: List<String> = emptyList()): Boolean {
        if (active.value == null) return true
        return verdict(id, ContentType.fromString(type), null, name, null, genres, null) != Verdict.HIDE
    }

    fun filterItems(items: List<MetaPreview>): List<MetaPreview> =
        if (active.value == null) items else items.filter(::allows)

    /**
     * The reason a detail page must not open [meta] for the active profile, or null when it may.
     * Waits up to [timeoutMs] for the title's TMDB facts; still unknown then counts as blocked.
     */
    suspend fun blockReason(meta: Meta, timeoutMs: Long = 6_000L): String? {
        val current = active.value ?: return null
        if (meta.type != ContentType.MOVIE && meta.type != ContentType.SERIES) return null
        var v = verdict(meta.id, meta.type, meta.imdbId, meta.name, meta.description, meta.genres, meta.ageRating)
        if (v == Verdict.UNDECIDED) {
            withTimeoutOrNull(timeoutMs) {
                while (v == Verdict.UNDECIDED) {
                    delay(150)
                    v = verdict(meta.id, meta.type, meta.imdbId, meta.name, meta.description, meta.genres, meta.ageRating)
                }
            }
        }
        if (v == Verdict.SHOW) return null
        val limit = current.limit
        val key = keyOf(meta.id, meta.type, meta.imdbId)
        val rating = RatingLimit.normalizeRating(meta.ageRating) ?: key?.let { tagCache[it]?.tags?.usCertification }
            ?.let { RatingLimit.normalizeRating(it) }
        return when {
            limit != null && rating != null && !limit.allows(rating) ->
                "Rated $rating. This profile is limited to ${limit.label.lowercase()} (${limit.detail.lowercase()})."
            limit != null && rating == null -> "This title has no US rating, so it's hidden on a profile limited to ${limit.label.lowercase()}."
            else -> "This title is hidden by this profile's content filters."
        }
    }

    private fun verdict(
        id: String,
        type: ContentType,
        imdbId: String?,
        name: String,
        description: String?,
        genres: List<String>,
        ageRating: String?
    ): Verdict {
        val current = active.value ?: return Verdict.SHOW
        if (type != ContentType.MOVIE && type != ContentType.SERIES) return Verdict.SHOW
        val key = keyOf(id, type, imdbId)
        val entry = key?.let(::freshEntry)
        val tags = entry?.tags

        current.filter?.let { filter ->
            val subject = FilterSubject(
                name = name,
                description = description,
                genreNames = genres,
                tags = tags,
                tmdbKey = null
            )
            if (filter.firstHit(subject) != null) return Verdict.HIDE
        }

        var undecided = false
        current.limit?.let { limit ->
            val rating = RatingLimit.normalizeRating(ageRating) ?: RatingLimit.normalizeRating(tags?.usCertification)
            when {
                rating != null -> if (!limit.allows(rating)) return Verdict.HIDE
                entry == null && key != null -> undecided = true
                else -> return Verdict.HIDE // no US rating anywhere: hidden under a limit
            }
        }
        if (current.needsTags && entry == null && key != null) undecided = true

        if (undecided) {
            request(key!!, MetaRef(id, type, imdbId))
            return Verdict.UNDECIDED
        }
        return Verdict.SHOW
    }

    private fun compile(settings: ProfileContentFilter?): Active? {
        if (settings == null || settings.isOff) return null
        val packs = buildList {
            builtInPacks.filter { it.id in settings.enabledPacks }.forEach(::add)
            val words = settings.myWords.filter { ContentFilter.tokenize(it).isNotEmpty() }
            if (words.isNotEmpty()) add(FilterPack(id = "my_words", words = words.map { PackWord(it) }))
        }
        val filter = packs.takeIf { it.isNotEmpty() }?.let(::ContentFilter)
        val needsTags = packs.any { it.keywordIds.isNotEmpty() || it.genreIds.isNotEmpty() || it.adult || it.japaneseAnimation || it.words.any { w -> w.tagNameToo } }
        return Active(settings.ratingLimit, filter, needsTags)
    }

    // ---------------------------------------------------------------- TMDB facts

    private fun keyOf(id: String, type: ContentType, imdbId: String?): String? {
        val kind = if (type == ContentType.MOVIE) "movie" else "tv"
        val base = id.removePrefix("movie:").removePrefix("series:").substringBefore('/')
        return when {
            base.startsWith("tmdb:") -> "$kind:tmdb:${base.removePrefix("tmdb:").substringBefore(':')}"
            base.startsWith("tt") -> "$kind:${base.substringBefore(':')}"
            imdbId?.startsWith("tt") == true -> "$kind:${imdbId.substringBefore(':')}"
            base.all { it.isDigit() } && base.isNotEmpty() -> "$kind:tmdb:$base"
            else -> null
        }
    }

    /** The cached facts for [key]; a failed lookup older than [TRANSIENT_RETRY_MS] is dropped so it's tried again. */
    private fun freshEntry(key: String): TagEntry? {
        val entry = tagCache[key] ?: return null
        if (entry.transient && System.currentTimeMillis() - entry.fetchedAtMs > TRANSIENT_RETRY_MS) {
            tagCache.remove(key, entry)
            return null
        }
        return entry
    }

    private fun request(key: String, ref: MetaRef) {
        if (tagCache.containsKey(key) || !pending.add(key)) return
        queue.trySend(key to ref)
    }

    private suspend fun fetchTags(ref: MetaRef): TitleTags? {
        val apiKey = BuildConfig.TMDB_API_KEY.ifBlank { tmdbService.apiKey() }
        if (apiKey.isBlank()) return null
        val mediaType = if (ref.type == ContentType.MOVIE) "movie" else "tv"
        val tmdbId = tmdbService.ensureTmdbId(ref.id, mediaType, ref.imdbId) ?: return null
        val append = if (mediaType == "movie") "keywords,release_dates" else "keywords,content_ratings"
        val url = "https://api.themoviedb.org/3/$mediaType/$tmdbId?api_key=$apiKey&append_to_response=$append"
        val body = okHttpClient.newCall(Request.Builder().url(url).build()).execute().use { response ->
            if (!response.isSuccessful) return null
            response.body?.string() ?: return null
        }
        val json = JSONObject(body)
        val genreIds = json.optJSONArray("genres").objects().mapTo(LinkedHashSet()) { it.optInt("id") }
        val keywordsJson = json.optJSONObject("keywords")
        val keywords = (keywordsJson?.optJSONArray("keywords") ?: keywordsJson?.optJSONArray("results")).objects()
        val usRating = if (mediaType == "movie") {
            json.optJSONObject("release_dates")?.optJSONArray("results").objects()
                .firstOrNull { it.optString("iso_3166_1") == "US" }
                ?.optJSONArray("release_dates").objects()
                .map { it.optString("certification") }
                .firstOrNull { it.isNotBlank() }
        } else {
            json.optJSONObject("content_ratings")?.optJSONArray("results").objects()
                .firstOrNull { it.optString("iso_3166_1") == "US" }
                ?.optString("rating")
                ?.takeIf { it.isNotBlank() }
        }
        return TitleTags(
            genreIds = genreIds,
            keywordIds = keywords.mapTo(LinkedHashSet()) { it.optInt("id") },
            keywordNames = keywords.map { it.optString("name").lowercase() },
            originalLanguage = json.optString("original_language").ifBlank { null },
            adult = json.optBoolean("adult", false),
            usCertification = usRating
        )
    }

    private fun JSONArray?.objects(): List<JSONObject> =
        if (this == null) emptyList() else (0 until length()).mapNotNull { optJSONObject(it) }

    private fun scheduleTick() {
        if (tickJob?.isActive == true) return
        tickJob = scope.launch {
            delay(350)
            bump()
        }
    }

    private fun bump() {
        _changes.value = _changes.value + 1
    }

    // ---------------------------------------------------------------- disk cache

    private val cacheFile: File get() = File(context.filesDir, "kk_title_tags.json")

    private suspend fun loadDisk() = diskMutex.withLock {
        runCatching {
            if (!cacheFile.exists()) return@runCatching
            val now = System.currentTimeMillis()
            val root = JSONObject(cacheFile.readText())
            root.keys().forEach { key ->
                val o = root.optJSONObject(key) ?: return@forEach
                val at = o.optLong("at")
                if (now - at > CACHE_TTL_MS) return@forEach
                val tags = o.optJSONObject("t")?.let { t ->
                    TitleTags(
                        genreIds = t.optJSONArray("g").ints().toSet(),
                        keywordIds = t.optJSONArray("k").ints().toCollection(LinkedHashSet()),
                        keywordNames = t.optJSONArray("n").strings(),
                        originalLanguage = t.optString("l").ifBlank { null },
                        adult = t.optBoolean("a"),
                        usCertification = t.optString("r").ifBlank { null }
                    )
                }
                tagCache.putIfAbsent(key, TagEntry(tags, at))
            }
        }.onFailure { Log.w(TAG, "tag cache unreadable: ${it.javaClass.simpleName}") }
        if (tagCache.isNotEmpty()) bump()
    }

    private fun scheduleSave() {
        if (saveJob?.isActive == true) return
        saveJob = scope.launch {
            delay(5_000)
            diskMutex.withLock {
                runCatching {
                    val root = JSONObject()
                    tagCache.entries.filter { !it.value.transient }.sortedByDescending { it.value.fetchedAtMs }.take(MAX_CACHE).forEach { (key, entry) ->
                        val o = JSONObject().put("at", entry.fetchedAtMs)
                        entry.tags?.let { t ->
                            o.put("t", JSONObject()
                                .put("g", JSONArray(t.genreIds.toList()))
                                .put("k", JSONArray(t.keywordIds.toList()))
                                .put("n", JSONArray(t.keywordNames))
                                .put("l", t.originalLanguage ?: "")
                                .put("a", t.adult)
                                .put("r", t.usCertification ?: ""))
                        }
                        root.put(key, o)
                    }
                    val tmp = File(cacheFile.parentFile, cacheFile.name + ".tmp")
                    tmp.writeText(root.toString())
                    tmp.renameTo(cacheFile)
                }
            }
        }
    }

    private fun JSONArray?.ints(): List<Int> = if (this == null) emptyList() else (0 until length()).map { optInt(it) }
    private fun JSONArray?.strings(): List<String> = if (this == null) emptyList() else (0 until length()).map { optString(it) }

    companion object {
        private const val TAG = "KkContentFilter"
        private const val WORKERS = 4
        private const val MAX_CACHE = 6_000
        private const val CACHE_TTL_MS = 30L * 24 * 60 * 60 * 1000
        private const val TRANSIENT_RETRY_MS = 10L * 60 * 1000

        /** Set once Hilt builds the manager (NuvioApplication injects it at start). */
        @Volatile
        var instance: ContentFilterManager? = null
            private set
    }
}
