package com.nuvio.tv.ui.screens.stream

import androidx.compose.runtime.mutableStateMapOf
import com.nuvio.tv.domain.model.Stream
import com.nuvio.tv.ui.screens.player.PlayerPlaybackNetworking
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.net.ConnectException
import java.net.HttpURLConnection
import java.net.UnknownHostException

/** One look at a movie / episode link: did it send video, how fast it started, how fast it downloads. */
internal data class VodProbe(val working: Boolean?, val firstByteMs: Long = 0, val mbps: Double = 0.0)

/**
 * Tests movie and episode links in the background (as on Mobile): highest quality first, six at a
 * time, up to 18 links. Links that send video get "⚡ Working" with their speed, and the best six
 * (sharpest, then fastest) go to the top of the list. Results are kept for 10 minutes.
 * Torrents, links that need preparing, and debrid links that aren't marked cached aren't tested —
 * opening those can start a download on the debrid account.
 */
internal object VodLinkChecker {
    private const val TTL_MILLIS = 10 * 60_000L
    private const val BATCH = 6
    private const val MAX_TESTS = 18
    private const val MAX_PENDING = 36
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val results = mutableStateMapOf<String, Pair<VodProbe, Long>>()

    private val resolverPath = Regex(
        """/(resolve|playback|download)/|realdebrid|alldebrid|premiumize|torbox|debridlink""",
        RegexOption.IGNORE_CASE
    )
    private val cachedMark = Regex("""\+\]|\[\w+\+|⚡|\bcached\b|\binstant\b""", RegexOption.IGNORE_CASE)
    private val htmlStart = Regex("""^\s*(<!doctype html|<html|<head|<body)""", RegexOption.IGNORE_CASE)

    private fun label(stream: Stream) = listOfNotNull(stream.name, stream.title, stream.description).joinToString(" ")

    private fun urlOf(stream: Stream): String? {
        if (stream.infoHash != null || stream.ytId != null || stream.externalUrl != null || stream.clientResolve != null) return null
        val url = stream.url?.trim()?.takeIf { it.startsWith("http://", true) || it.startsWith("https://", true) } ?: return null
        if (resolverPath.containsMatchIn(url) && !cachedMark.containsMatchIn(label(stream))) return null
        return url
    }

    private fun headersOf(stream: Stream): Map<String, String> =
        stream.behaviorHints?.proxyHeaders?.request.orEmpty().filter { (k, v) -> k.isNotBlank() && v.isNotBlank() }

    private fun keyOf(stream: Stream): String? =
        urlOf(stream)?.let { url -> url + "|" + headersOf(stream).entries.sortedBy { it.key }.joinToString() }

    fun probe(stream: Stream): VodProbe? = keyOf(stream)?.let { results[it]?.first }

    fun isWorking(stream: Stream): Boolean = probe(stream)?.working == true

    // ---- Connection-aware pick ----
    /** Recent download speeds of links that worked: the best of them is about what this internet can do. */
    private val recentMbps = ArrayDeque<Double>()

    /** About how fast this TV's internet is (Mbps), once a few links have been measured; null until then. */
    fun connectionMbps(): Double? = synchronized(recentMbps) {
        if (recentMbps.size < 3) null else recentMbps.max()
    }

    /** Roughly what each picture needs to play without stalling (generous: the 1 MB test reads low). */
    private fun needMbps(height: Int): Double = when {
        height >= 2160 -> 15.0
        height >= 1440 -> 10.0
        height >= 1080 -> 5.0
        height >= 720 -> 2.5
        else -> 0.0
    }

    /**
     * The picture a link can really deliver here: a 4K link that downloads (or an internet connection
     * that runs) too slowly for 4K counts as the best quality it can keep up with.
     */
    fun effectiveHeight(stream: Stream, advertised: Int = LiveLinkChecker.advertisedHeight(label(stream))): Int {
        val height = advertised
        val linkMbps = probe(stream)?.mbps?.takeIf { it > 0 } ?: return height
        val can = minOf(linkMbps, connectionMbps() ?: Double.MAX_VALUE)
        if (needMbps(height) <= can) return height
        return listOf(1440, 1080, 720, 480).firstOrNull { it < height && needMbps(it) <= can } ?: 0
    }

    /** Sharpest it can really play first, then the fastest download. */
    private fun rank(stream: Stream): Double =
        effectiveHeight(stream) * 1_000.0 + (probe(stream)?.mbps ?: 0.0).coerceAtMost(999.0)

    fun top(streams: List<Stream>, count: Int = 6): List<Stream> =
        streams.filter { isWorking(it) }.distinctBy { keyOf(it) }.sortedByDescending { rank(it) }.take(count)

    // ---- Testing queue: lists keep growing as add-ons answer, so links are queued, not restarted ----
    private val lock = Any()
    private val pending = LinkedHashMap<String, Triple<String, Map<String, String>, Int>>()
    private val inFlight = HashSet<String>()
    private var worker: Job? = null

    /** Queues up to 18 of the list's untested links (best quality first) and tests them six at a time. */
    /**
     * Set while "Best tested link" auto-play is the mode: 1080p links are tested first (then
     * 4K/1440p, 720p, unknown, SD), since that's what it wants to play.
     */
    @Volatile var preferFullHd = false

    private fun priority(stream: Stream): Int {
        val height = LiveLinkChecker.advertisedHeight(label(stream))
        // Max auto-play quality: on a low-end device 4K links are tested last.
        if (com.nuvio.tv.core.player.AutoPlayQuality.isOverCap(height)) return 0
        if (!preferFullHd) return height
        return when {
            height in 1080 until 1440 -> 5
            height >= 1440 -> 4
            height >= 720 -> 3
            height == 0 -> 2
            else -> 1
        }
    }

    /** Tests still queued or running. */
    fun isBusy(): Boolean = synchronized(lock) { pending.isNotEmpty() || inFlight.isNotEmpty() || worker?.isActive == true }

    /** The add-on says the debrid service already has it ("[RD+]", "+]", "⚡", "cached", "instant"). */
    fun isCached(stream: Stream): Boolean =
        cachedMark.containsMatchIn(label(stream)) ||
            stream.debridCacheStatus?.state == com.nuvio.tv.domain.model.StreamDebridCacheState.CACHED

    fun check(streams: List<Stream>) {
        val time = System.currentTimeMillis()
        val wanted = streams
            .mapNotNull { s -> keyOf(s)?.let { k -> Triple(k, s, urlOf(s)!!) } }
            .distinctBy { it.first }
            .filter { (k, _, _) -> results[k]?.let { time - it.second > TTL_MILLIS } ?: true }
            .sortedByDescending { priority(it.second) }
            .take(MAX_TESTS)
        if (wanted.isEmpty()) return
        synchronized(lock) {
            wanted.forEach { (k, s, url) ->
                if (k !in inFlight && k !in pending) {
                    pending[k] = Triple(url, headersOf(s), priority(s))
                }
            }
            // Keep the queue short: the sharpest links matter most.
            if (pending.size > MAX_PENDING) {
                val keep = pending.entries.sortedByDescending { it.value.third }.take(MAX_PENDING).map { it.key }.toSet()
                pending.keys.retainAll(keep)
            }
            if (worker?.isActive != true) worker = scope.launch { drain() }
        }
    }

    private suspend fun drain() {
        while (true) {
            // Link tests are for the screen in front of the viewer: they wait in the background.
            com.nuvio.tv.core.performance.AppForeground.awaitVisible()
            val batch = synchronized(lock) {
                if (pending.isEmpty()) { worker = null; return }
                pending.entries.sortedByDescending { it.value.third }.take(BATCH)
                    .map { it.key to it.value }
                    .also { picked -> picked.forEach { (k, _) -> pending.remove(k); inFlight += k } }
            }
            val probes = coroutineScope {
                batch.map { (k, v) ->
                    async {
                        k to (withTimeoutOrNull(9_000) { runCatching { probeLink(v.first, v.second) }.getOrNull() }
                            ?: VodProbe(null))
                    }
                }.awaitAll()
            }
            probes.forEach { (_, p) ->
                if (p.working == true && p.mbps > 0) synchronized(recentMbps) {
                    recentMbps.addLast(p.mbps)
                    while (recentMbps.size > 20) recentMbps.removeFirst()
                }
            }
            withContext(Dispatchers.Main) { probes.forEach { (k, p) -> results[k] = p to System.currentTimeMillis() } }
            synchronized(lock) { batch.forEach { (k, _) -> inFlight -= k } }
        }
    }

    /** Asks for the first 1 MB, timing the first byte and the download speed (at most 4 s of reading). */
    private suspend fun probeLink(url: String, headers: Map<String, String>): VodProbe = withContext(Dispatchers.IO) {
        val started = System.nanoTime()
        try {
            val connection: HttpURLConnection = PlayerPlaybackNetworking.openConnection(
                url = url,
                headers = headers,
                method = "GET",
                connectTimeoutMs = 7_000,
                readTimeoutMs = 7_000,
                range = "bytes=0-1048575",
            )
            try {
                val code = connection.responseCode
                if (code == 404 || code == 410 || code in 500..504 || code == 401 || code == 403 || code == 416) {
                    return@withContext VodProbe(false)
                }
                if (code !in 200..299) return@withContext VodProbe(null)
                if (connection.contentType.orEmpty().contains("text/html", ignoreCase = true)) return@withContext VodProbe(false)
                var firstByteMs = 0L
                var total = 0L
                val readStart = System.nanoTime()
                connection.inputStream.use { input ->
                    val buffer = ByteArray(65_536)
                    while (total < 1_048_576) {
                        val n = input.read(buffer)
                        if (n <= 0) break
                        if (total == 0L) {
                            firstByteMs = (System.nanoTime() - started) / 1_000_000
                            if (htmlStart.containsMatchIn(String(buffer, 0, minOf(n, 200)))) return@withContext VodProbe(false)
                        }
                        total += n
                        if (System.nanoTime() - readStart > 4_000_000_000L) break
                    }
                }
                if (total == 0L) return@withContext VodProbe(null)
                val seconds = ((System.nanoTime() - readStart) / 1e9).coerceAtLeast(0.05)
                VodProbe(true, firstByteMs, total * 8 / seconds / 1_000_000.0)
            } finally {
                connection.disconnect()
            }
        } catch (_: UnknownHostException) {
            VodProbe(false)
        } catch (_: ConnectException) {
            VodProbe(false)
        } catch (_: Exception) {
            VodProbe(null)
        }
    }
}
