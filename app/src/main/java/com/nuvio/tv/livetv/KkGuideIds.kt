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

/**
 * The exact TV guide channel for every lineup channel. The guide (epgshare01 US2) used to be
 * matched by name alone, which picked the wrong guide channel for many of them (a Pacific or
 * Spanish feed, a sports spin-off, or nothing for the networks). The guide's own channel id list
 * ([IDS_URL]) is read and the right id is put in the playlist as the channel's tvg-id:
 * the national / East / HD feed, never Pacific, West, Spanish or "alternate" feeds.
 */
@Singleton
class KkGuideIds @Inject constructor(
    @ApplicationContext private val context: Context,
) {
    private val lock = Mutex()
    private var cache: Pair<Long, Map<String, String>>? = null
    private val file: File get() = File(context.filesDir, "kk_guide_us2_ids.txt")

    /** Lineup channel name → guide channel id. Empty when the id list can't be had. */
    suspend fun ids(): Map<String, String> = withContext(Dispatchers.IO) {
        lock.withLock {
            val now = System.currentTimeMillis()
            cache?.let { (at, map) -> if (now - at < TTL_MILLIS && map.isNotEmpty()) return@withContext map }
            val saved = file.takeIf { it.exists() }
            val fresh = saved != null && now - saved.lastModified() < TTL_MILLIS
            val text = if (fresh) runCatching { saved!!.readText() }.getOrNull()
            else runCatching { download() }.onSuccess { runCatching { file.writeText(it) } }.getOrNull()
                ?: runCatching { saved?.readText() }.getOrNull()
            val map = text?.let { pick(it.lines()) }.orEmpty()
            cache = now to map
            if (map.isNotEmpty()) current = map
            map
        }
    }

    private fun download(): String {
        val c = (URL(IDS_URL).openConnection() as HttpURLConnection).apply {
            connectTimeout = 15_000
            readTimeout = 30_000
            setRequestProperty("User-Agent", "KableKillersTV")
        }
        try {
            if (c.responseCode != 200) error("HTTP ${c.responseCode}")
            val body = c.inputStream.bufferedReader().use { it.readText() }
            if (!body.contains(".us2")) error("Not the id list")
            return body
        } finally {
            c.disconnect()
        }
    }

    companion object {
        /**
         * The last id list (lineup channel name → guide id), for the guide matching: a Kable Killers
         * channel (tvg-id "kk.…") is matched to exactly this guide channel and not by its name.
         */
        @Volatile
        var current: Map<String, String> = emptyMap()
            private set

        /** The guide id for a Kable Killers playlist channel, or null for any other channel. */
        fun guideIdFor(tvgId: String?, name: String): String? =
            if (tvgId != null && tvgId.startsWith("kk.")) current[name] else null

        const val IDS_URL = "https://epgshare01.online/epgshare01/epg_ripper_US2.txt"
        private const val TTL_MILLIS = 3 * 24 * 60 * 60_000L

        private val idPattern = Regex("""[A-Za-z0-9][^\s,;"]*\.us2""")
        /** "ABC National Feed", "CBS Streaming SD East feed": the network's own national feed. */
        private val networkFeed = Regex("""^(abc|cbs|nbc|fox|pbs|cw)\b(?!.*\b(news|sports?|business)\b).*\b(national|east)\b""", RegexOption.IGNORE_CASE)
        private val skip = Regex("""espa[nñ]ol|deportes|latino|latin\b|musica|\bfamilia\b|international""", RegexOption.IGNORE_CASE)

        /** The best guide id per lineup channel from the id list. */
        internal fun pick(lines: List<String>): Map<String, String> {
            val best = HashMap<String, Pair<Int, String>>()
            lines.forEach { line ->
                val id = idPattern.find(line.trim())?.value ?: return@forEach
                val base = id.removeSuffix(".us2")
                if (skip.containsMatchIn(base)) return@forEach
                val words = base.replace(Regex("""\([^)]*\)"""), " ")
                    .replace(Regex("""[._:\-]+"""), " ")
                    .replace(Regex("""\s+"""), " ").trim()
                if (words.isEmpty()) return@forEach
                val core = networkFeed.find(words)?.let { KkCoreLineup.match(it.groupValues[1]) }
                    ?: KkCoreLineup.match(words)
                    ?: KkCoreLineup.match(words.removePrefix("The ").removePrefix("the "))
                    ?: sameBothWays(words)
                    ?: return@forEach
                val score = scoreOf(base, words, core)
                val cur = best[core.name]
                if (cur == null || score < cur.first) best[core.name] = score to id
            }
            return best.mapValues { it.value.second }
        }

        /** "FS1 Fox Sports 1 HD": the short name and the long name both say the same channel. */
        private fun sameBothWays(words: String): KkCoreChannel? {
            val first = words.substringBefore(' ')
            val rest = words.substringAfter(' ', "")
            if (rest.isEmpty()) return null
            val a = KkCoreLineup.match(first) ?: return null
            return a.takeIf { KkCoreLineup.match(rest) === it }
        }

        /** Lower is better. */
        private fun scoreOf(base: String, words: String, core: KkCoreChannel): Int {
            val lower = base.lowercase()
            var score = 0
            if ("pacific" in lower || Regex("""\bwest\b""").containsMatchIn(lower.replace('.', ' '))) score += 50
            if (Regex("""alternate|outer|4k""").containsMatchIn(lower.replace('.', ' '))) score += 30
            if (Regex("""\bsd\b""").containsMatchIn(lower.replace('.', ' '))) score += 10
            if (core.group == "Local") {
                // The national network feed, not one city's station.
                if ("national" in lower || "east" in lower) score -= 5 else score += 20
                if ("live.stream" in lower || "(live" in lower) score += 10
            } else if (kkKey(words) !in core.keys) {
                // "ESPN HD" is ESPN itself; anything longer is less certain.
                val stripped = kkKey(words.replace(Regex("""\b(HD|East|Channel|Network|TV)\b""", RegexOption.IGNORE_CASE), ""))
                if (stripped !in core.keys) score += 5
            }
            if (Regex("""\bhd\b""").containsMatchIn(lower.replace('.', ' '))) score -= 1
            return score
        }
    }
}
