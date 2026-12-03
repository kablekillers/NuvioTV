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
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val results = mutableStateMapOf<String, Pair<VodProbe, Long>>()
    private var job: Job? = null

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

    /** Sharpest first, then the fastest download. */
    private fun rank(stream: Stream): Double =
        LiveLinkChecker.advertisedHeight(label(stream)) * 1_000.0 + (probe(stream)?.mbps ?: 0.0).coerceAtMost(999.0)

    fun top(streams: List<Stream>, count: Int = 6): List<Stream> =
        streams.filter { isWorking(it) }.distinctBy { keyOf(it) }.sortedByDescending { rank(it) }.take(count)

    fun check(streams: List<Stream>) {
        val time = System.currentTimeMillis()
        val queue = streams
            .mapNotNull { s -> keyOf(s)?.let { k -> Triple(k, urlOf(s)!!, s) } }
            .distinctBy { it.first }
            .filter { (k, _, _) -> results[k]?.let { time - it.second > TTL_MILLIS } ?: true }
            .sortedByDescending { LiveLinkChecker.advertisedHeight(label(it.third)) }
            .take(MAX_TESTS)
        if (queue.isEmpty()) return
        job?.cancel()
        job = scope.launch {
            for (batch in queue.chunked(BATCH)) {
                val probes = batch.map { (k, url, s) ->
                    async {
                        k to (withTimeoutOrNull(9_000) { runCatching { probeLink(url, headersOf(s)) }.getOrNull() }
                            ?: VodProbe(null))
                    }
                }.awaitAll()
                withContext(Dispatchers.Main) { probes.forEach { (k, p) -> results[k] = p to System.currentTimeMillis() } }
            }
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
