package com.nuvio.tv.ui.screens.stream

import androidx.compose.runtime.mutableStateMapOf
import com.nuvio.tv.domain.model.Stream
import com.nuvio.tv.ui.screens.player.PlayerPlaybackNetworking
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.net.ConnectException
import java.net.HttpURLConnection
import java.net.URI
import java.net.UnknownHostException

/** Verified: the link was tested and plays. Ok: not clearly dead (unclear answers count as fine). */
internal enum class LinkHealth { Checking, Verified, Ok, Dead }

/**
 * Live sports / TV links are listed right away and tested in the background, highest quality
 * first, six at a time, stopping once one works; only links that are clearly dead twice in a
 * row are hidden (and never all of them). Results are kept for 30 seconds.
 * Torrent, debrid, YouTube and external-app links aren't tested.
 */
internal object LiveLinkChecker {
    /** How long a result is kept (as in reelhumann's Sports Hub: fresh, so a link that died is noticed). */
    private const val TTL_MILLIS = 30_000L
    /** Links checked at the same time. */
    private const val BATCH = 6
    /** Most links checked for one list. */
    private const val MAX_PROBES = 24
    private val liveTypes = setOf("tv", "sport", "sports", "channel", "channels", "livetv", "live", "event", "events")
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val gate = Semaphore(BATCH)
    private val results = mutableStateMapOf<String, Pair<LinkHealth, Long>>()
    private val resolution = Regex("""\b(2160|1440|1080|720|576|540|480|360|240)p\b""", RegexOption.IGNORE_CASE)
    private val uhd = Regex("""\b(4k|uhd)\b""", RegexOption.IGNORE_CASE)

    fun appliesTo(type: String?): Boolean = type?.lowercase()?.trim() in liveTypes

    private fun directUrl(stream: Stream): String? {
        if (stream.infoHash != null || stream.ytId != null || stream.externalUrl != null || stream.clientResolve != null) {
            return null
        }
        return stream.url?.trim()?.takeIf { it.startsWith("http://", true) || it.startsWith("https://", true) }
    }

    private fun headersOf(stream: Stream): Map<String, String> =
        stream.behaviorHints?.proxyHeaders?.request.orEmpty()
            .filter { (key, value) -> key.isNotBlank() && value.isNotBlank() }

    private fun key(stream: Stream): String? = directUrl(stream)
        ?.let { url -> url + "|" + headersOf(stream).entries.sortedBy { it.key }.joinToString() }

    fun isTestable(stream: Stream): Boolean = directUrl(stream) != null

    /** The picture height a link says it has (1080 for "1080p", 2160 for "4K"), 0 when it doesn't say. */
    fun advertisedHeight(vararg labels: String?): Int {
        val text = labels.filterNotNull().joinToString(" ")
        return resolution.find(text)?.groupValues?.get(1)?.toIntOrNull() ?: if (uhd.containsMatchIn(text)) 2160 else 0
    }

    private fun heightOf(stream: Stream): Int =
        maxOf(stream.qualityValue, advertisedHeight(stream.name, stream.title, stream.description))

    /** null when the link isn't tested (always shown). */
    fun health(stream: Stream): LinkHealth? {
        val key = key(stream) ?: return null
        val (health, at) = results[key] ?: return null
        // An old answer no longer counts (a link still being checked does).
        return if (health == LinkHealth.Checking || System.currentTimeMillis() - at < TTL_MILLIS) health else null
    }

    /**
     * Tests the list like reelhumann's Sports Hub: the highest quality first, six at a time, and it
     * stops once a link works (the rest are shown untested). Results are kept for 30 seconds.
     * Only a clear "dead" (twice) hides a link; slow or unclear answers count as working.
     */
    fun check(streams: List<Stream>) {
        val time = System.currentTimeMillis()
        val fresh = { stream: Stream ->
            val existing = key(stream)?.let { results[it] }
            existing != null && (existing.first == LinkHealth.Checking || time - existing.second < TTL_MILLIS)
        }
        val testable = streams.filter { key(it) != null }.distinctBy { key(it) }
        // A link that just answered is still fresh: nothing to do.
        if (testable.any { s -> key(s)?.let { results[it] }?.let { it.first == LinkHealth.Verified && time - it.second < TTL_MILLIS } == true }) return
        val todo = testable.filterNot(fresh).sortedWith(
            compareByDescending<Stream> { listOf(it.name, it.title, it.description).any { l -> l?.contains('⚡') == true } }
                .thenByDescending(::heightOf)
        )
        if (todo.isEmpty()) return
        todo.take(MAX_PROBES).forEach { results[key(it)!!] = LinkHealth.Checking to time }
        scope.launch {
            var stopped = false
            todo.take(MAX_PROBES).chunked(BATCH).forEach { batch ->
                if (stopped) {
                    // Not needed: shown untested.
                    withContext(Dispatchers.Main) { batch.forEach { results.remove(key(it)!!) } }
                    return@forEach
                }
                val answers = batch.map { stream ->
                    async {
                        gate.withPermit {
                            val url = directUrl(stream)!!
                            val headers = headersOf(stream)
                            val first = withTimeoutOrNull(20_000) { probe(url, headers) }
                            val answer = if (first == false) withTimeoutOrNull(20_000) { probe(url, headers) } else first
                            stream to answer
                        }
                    }
                }.awaitAll()
                withContext(Dispatchers.Main) {
                    val now = System.currentTimeMillis()
                    answers.forEach { (stream, answer) ->
                        results[key(stream)!!] = when (answer) {
                            false -> LinkHealth.Dead
                            true -> LinkHealth.Verified
                            null -> LinkHealth.Ok
                        } to now
                    }
                }
                if (answers.any { it.second == true }) stopped = true
            }
        }
    }

    private val firstWorkingCache = java.util.concurrent.ConcurrentHashMap<String, Pair<String, Long>>()

    /**
     * The links in [items] (already in the order you'd pick them) checked six at a time until one
     * works, as in reelhumann's Sports Hub. Returns them with that one first, clearly dead ones
     * last (never dropped). The working link is remembered for 30 seconds under [cacheKey], so
     * coming straight back doesn't check again.
     */
    suspend fun <T> firstWorking(
        cacheKey: String,
        items: List<T>,
        url: (T) -> String,
        headers: (T) -> Map<String, String>,
        timeoutMillis: Long = 6_000,
    ): FirstWorking<T> = coroutineScope {
        if (items.isEmpty()) return@coroutineScope FirstWorking(null, items)
        firstWorkingCache[cacheKey]?.let { (winner, at) ->
            if (System.currentTimeMillis() - at < TTL_MILLIS) {
                val hit = items.firstOrNull { url(it) == winner }
                if (hit != null) return@coroutineScope FirstWorking(hit, listOf(hit) + items.filter { it !== hit })
            }
        }
        val dead = mutableListOf<T>()
        var winner: T? = null
        for (batch in items.take(MAX_PROBES).chunked(BATCH)) {
            val answers = batch.map { item ->
                async { item to withTimeoutOrNull(timeoutMillis) { runCatching { probe(url(item), headers(item)) }.getOrNull() } }
            }.awaitAll()
            dead += answers.filter { it.second == false }.map { it.first }
            winner = answers.firstOrNull { it.second == true }?.first
            if (winner != null) break
        }
        val found = winner
        if (found != null) firstWorkingCache[cacheKey] = url(found) to System.currentTimeMillis()
        val rest = items.filter { it !== found && it !in dead }
        FirstWorking(found, listOfNotNull(found) + rest + dead)
    }

    // ---- Live TV: dropped links, measured picture, sharpest pick ----

    private const val FAILED_TTL_MILLIS = 120_000L
    private val failed = java.util.concurrent.ConcurrentHashMap<String, Long>()
    private val measured = java.util.concurrent.ConcurrentHashMap<String, Int>()
    private val streamInfRes = Regex("""RESOLUTION=\d+x(\d+)""", RegexOption.IGNORE_CASE)

    private fun keyOf(url: String, headers: Map<String, String>) =
        url + "|" + headers.filter { (k, v) -> k.isNotBlank() && v.isNotBlank() }.entries.sortedBy { it.key }.joinToString()

    /** The add-on marks its best links with ⚡ (PenguPlay: "the theoretical best to use"). */
    fun isBolt(vararg labels: String?): Boolean = labels.any { it?.contains('\u26A1') == true }

    /** A link that dropped while playing: skipped for two minutes so the next best one is used. */
    fun markFailed(url: String, headers: Map<String, String>) {
        failed[keyOf(url, headers)] = System.currentTimeMillis()
    }

    fun isRecentlyFailed(url: String, headers: Map<String, String>): Boolean =
        failed[keyOf(url, headers)]?.let { System.currentTimeMillis() - it < FAILED_TTL_MILLIS } ?: false

    /** The best picture height a tested link's HLS master listed (RESOLUTION=…x1080), or null. */
    fun measuredHeight(url: String, headers: Map<String, String>): Int? = measured[keyOf(url, headers)]

    /**
     * Live TV's pick: ⚡ links first, then HD by advertised resolution, links that don't say after HD
     * and SD last; links that just dropped are left out. Six at a time; of the links in a batch that
     * play, the sharpest measured one wins. Returns all of them, that one first.
     */
    suspend fun <T> pickSharpest(
        cacheKey: String,
        items: List<T>,
        url: (T) -> String,
        headers: (T) -> Map<String, String>,
        label: (T) -> String,
        timeoutMillis: Long = 7_000,
    ): FirstWorking<T> = coroutineScope {
        if (items.isEmpty()) return@coroutineScope FirstWorking(null, items)
        val (dropped, usable) = items.partition { isRecentlyFailed(url(it), headers(it)) }
        val order = usable.sortedByDescending {
            val h = advertisedHeight(label(it))
            (if (isBolt(label(it))) 100_000 else 0) + (if (h == 0) 600 else h)
        }
        firstWorkingCache[cacheKey]?.let { (winner, at) ->
            if (System.currentTimeMillis() - at < TTL_MILLIS) {
                val hit = order.firstOrNull { url(it) == winner }
                if (hit != null) return@coroutineScope FirstWorking(hit, listOf(hit) + order.filter { it !== hit } + dropped)
            }
        }
        val dead = mutableListOf<T>()
        var winner: T? = null
        for (batch in order.take(MAX_PROBES).chunked(BATCH)) {
            val answers = batch.map { item ->
                async { item to withTimeoutOrNull(timeoutMillis) { runCatching { probe(url(item), headers(item)) }.getOrNull() } }
            }.awaitAll()
            dead += answers.filter { it.second == false }.map { it.first }
            val playing = answers.filter { it.second == true }.map { it.first }
            if (playing.isNotEmpty()) {
                winner = playing.maxBy { measuredHeight(url(it), headers(it))?.takeIf { h -> h > 0 } ?: advertisedHeight(label(it)) }
                break
            }
        }
        val found = winner
        if (found != null) firstWorkingCache[cacheKey] = url(found) to System.currentTimeMillis()
        val rest = order.filter { it !== found && it !in dead }
        FirstWorking(found, listOfNotNull(found) + rest + dead + dropped)
    }

    /** [working]: the link that answered (null when none did); [ordered]: all of them, that one first. */
    data class FirstWorking<T>(val working: T?, val ordered: List<T>)

    /** One quick check of a link: false = clearly dead, true = works, null = can't tell. */
    suspend fun probeOnce(url: String, headers: Map<String, String>): Boolean? = probe(url, headers)

    private val htmlStart = Regex("""^\s*(<!doctype html|<html|<head|<body)""", RegexOption.IGNORE_CASE)
    private val mediaPath = Regex("""\.(m3u8|mp4|mkv|ts|mpd)(\?|$)""", RegexOption.IGNORE_CASE)

    /** Status codes that mean the link itself is gone, not "busy" or "needs a token". */
    private fun isGoneStatus(code: Int) = code == 404 || code == 410 || code in 500..504

    private sealed interface Probe {
        class Answer(val code: Int, val contentType: String?, val body: ByteArray) : Probe
        data object HostDown : Probe
        data object NoAnswer : Probe
    }

    /** false = clearly dead, true = works, null = can't tell (treated as working). */
    private suspend fun probe(url: String, headers: Map<String, String>): Boolean? = withContext(Dispatchers.IO) {
        when (val first = fetchStart(url, headers)) {
            Probe.HostDown -> false
            Probe.NoAnswer -> null
            is Probe.Answer -> {
                if (isGoneStatus(first.code)) return@withContext false
                if (first.code !in 200..299) return@withContext null
                val text = first.body.decodeToString()
                if (text.trimStart().startsWith("#EXTM3U")) {
                    val lines = text.lines().map { it.trim() }.filter { it.isNotEmpty() }
                    // The sharpest picture the master lists, for the Live TV source list.
                    streamInfRes.findAll(text).mapNotNull { it.groupValues[1].toIntOrNull() }.maxOrNull()
                        ?.let { measured[keyOf(url, headers)] = it }
                    val variantIndex = lines.indexOfFirst { it.startsWith("#EXT-X-STREAM-INF") }
                    val variant = if (variantIndex >= 0) lines.drop(variantIndex + 1).firstOrNull { !it.startsWith("#") } else null
                    if (variant != null) {
                        val variantUrl = runCatching { URI(url).resolve(variant).toString() }.getOrNull()
                            ?: return@withContext true
                        val second = fetchStart(variantUrl, headers)
                        if (second == Probe.HostDown) return@withContext false
                        if (second is Probe.Answer && isGoneStatus(second.code)) return@withContext false
                    }
                    return@withContext true
                }
                val looksHtml = first.contentType?.contains("text/html", ignoreCase = true) == true ||
                    htmlStart.containsMatchIn(text.take(200))
                // A web page where a video file / playlist should be is an error or "offline" page.
                !(looksHtml && mediaPath.containsMatchIn(url))
            }
        }
    }

    private fun fetchStart(url: String, headers: Map<String, String>): Probe = try {
        val connection: HttpURLConnection = PlayerPlaybackNetworking.openConnection(
            url = url,
            headers = headers,
            method = "GET",
            connectTimeoutMs = 8_000,
            readTimeoutMs = 8_000,
            range = "bytes=0-16383",
        )
        try {
            val code = connection.responseCode
            val bytes = if (code in 200..299) {
                connection.inputStream.use { input ->
                    val buffer = ByteArray(16_384)
                    var read = 0
                    while (read < buffer.size) {
                        val n = input.read(buffer, read, buffer.size - read)
                        if (n <= 0) break
                        read += n
                    }
                    buffer.copyOf(read)
                }
            } else ByteArray(0)
            Probe.Answer(code, connection.contentType, bytes)
        } finally {
            connection.disconnect()
        }
    } catch (_: UnknownHostException) {
        Probe.HostDown
    } catch (_: ConnectException) {
        Probe.HostDown
    } catch (_: Exception) {
        Probe.NoAnswer
    }
}
