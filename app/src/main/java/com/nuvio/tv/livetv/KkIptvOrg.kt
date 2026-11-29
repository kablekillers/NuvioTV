package com.nuvio.tv.livetv

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import javax.inject.Inject
import javax.inject.Singleton

/** One free link for a lineup channel from the iptv-org US list. */
data class KkIptvLink(
    val url: String,
    val title: String,
    val logo: String?,
    val headers: Map<String, String>,
    /** Lower is better: national feed, East, always on, not geo-blocked. */
    val order: Int,
)

/**
 * The iptv-org US playlist ([PLAYLIST], about 1,500 channels), cut down to the Kable Killers lineup
 * (the classic cable channels of about ten years ago, [KkCoreLineup]). These free links are tried
 * first when a channel plays; the add-ons are only asked when none of them answers.
 *
 * The list is kept on the device and fetched again every [TTL_MILLIS], so Live TV doesn't wait on it.
 */
@Singleton
class KkIptvOrg @Inject constructor(
    @ApplicationContext private val context: Context,
) {
    private val lock = Mutex()
    private var cache: Pair<Long, Map<String, List<KkIptvLink>>>? = null
    private val file: File get() = File(context.filesDir, "kk_iptv_us.m3u")

    /** Lineup channel name → its links, best first. Empty when the list can't be had. */
    suspend fun links(): Map<String, List<KkIptvLink>> = withContext(Dispatchers.IO) {
        lock.withLock {
            val now = System.currentTimeMillis()
            cache?.let { (at, map) -> if (now - at < TTL_MILLIS && map.isNotEmpty()) return@withContext map }
            val saved = file.takeIf { it.exists() }
            val fresh = saved != null && now - saved.lastModified() < TTL_MILLIS
            val text = if (fresh) {
                runCatching { saved!!.readText() }.getOrNull()
            } else {
                runCatching { download() }.onSuccess { body ->
                    runCatching { file.writeText(body) }
                }.getOrNull() ?: runCatching { saved?.readText() }.getOrNull()
            }
            val map = text?.let { parse(it) }.orEmpty()
            cache = (if (fresh || text == null) (saved?.lastModified() ?: now) else now) to map
            map
        }
    }

    private fun download(): String {
        var address = PLAYLIST
        repeat(5) {
            val c = (URL(address).openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = false
                connectTimeout = 15_000
                readTimeout = 30_000
                setRequestProperty("User-Agent", "KableKillersTV")
            }
            try {
                val code = c.responseCode
                if (code in 300..399) {
                    address = URL(URL(address), c.getHeaderField("Location") ?: error("redirect")).toString()
                    return@repeat
                }
                if (code != 200) error("HTTP $code")
                val body = c.inputStream.bufferedReader().use { it.readText() }
                if (!body.startsWith("#EXTM3U")) error("Not a playlist")
                return body
            } finally {
                c.disconnect()
            }
        }
        error("Too many redirects")
    }

    companion object {
        const val PLAYLIST = "https://iptv-org.github.io/iptv/countries/us.m3u"
        private const val TTL_MILLIS = 12 * 60 * 60_000L

        private val attr = Regex("""([a-zA-Z-]+)="([^"]*)"""")
        /** "(1080p)", "(United States)", "[Geo-blocked]", "[Not 24/7]". */
        private val bracketed = Regex("""\s*\([^)]*\)|\s*\[[^\]]*\]""")

        /** Pulls the lineup channels out of the playlist text. */
        internal fun parse(text: String): Map<String, List<KkIptvLink>> {
            val out = HashMap<String, MutableList<KkIptvLink>>()
            var title: String? = null
            var logo: String? = null
            val headers = HashMap<String, String>()
            text.lineSequence().forEach { raw ->
                val line = raw.trim()
                when {
                    line.startsWith("#EXTINF") -> {
                        title = line.substringAfterLast(',').trim()
                        logo = attr.findAll(line.substringBeforeLast(',')).firstOrNull { it.groupValues[1] == "tvg-logo" }?.groupValues?.get(2)
                            ?.takeIf { it.startsWith("http") }
                        headers.clear()
                    }
                    line.startsWith("#EXTVLCOPT:http-user-agent=") -> headers["User-Agent"] = line.substringAfter('=').trim()
                    line.startsWith("#EXTVLCOPT:http-referrer=") -> headers["Referer"] = line.substringAfter('=').trim()
                    line.startsWith("#") || line.isEmpty() -> Unit
                    else -> {
                        val name = title ?: return@forEach
                        title = null
                        if (!line.startsWith("http", ignoreCase = true)) return@forEach
                        val core = matchCore(name) ?: return@forEach
                        out.getOrPut(core.name) { mutableListOf() } += KkIptvLink(
                            url = line,
                            title = name,
                            logo = logo,
                            headers = HashMap(headers),
                            order = orderOf(name, core),
                        )
                    }
                }
            }
            return out.mapValues { (_, links) -> links.sortedBy { it.order }.distinctBy { it.url } }
        }

        /** The lineup channel an iptv-org name stands for ("Fox (United States) KCPQ (1080p)" → FOX). */
        internal fun matchCore(title: String): KkCoreChannel? {
            val clean = title.replace(bracketed, "").replace(Regex("""\s+"""), " ").trim()
            if (clean.isEmpty()) return null
            return KkCoreLineup.match(clean) ?: KkCoreLineup.match(clean.removePrefix("The ").removePrefix("the "))
        }

        private fun orderOf(title: String, core: KkCoreChannel): Int {
            var order = 0
            val lower = title.lowercase()
            if ("geo-blocked" in lower) order += 40
            if ("not 24/7" in lower) order += 20
            if (Regex("""\bwest\b""").containsMatchIn(lower)) order += 5
            // The national network feed before a local station (for the Local channels).
            val clean = title.replace(bracketed, "").trim()
            if (core.group == "Local" && kkKey(clean) !in core.keys) order += 10
            // Better picture first among equals.
            order += when {
                "1080p" in lower -> 0
                "720p" in lower -> 1
                else -> 2
            }
            return order
        }
    }
}
