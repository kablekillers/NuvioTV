package com.music.bitchord.data.lyrics

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import okhttp3.HttpUrl.Companion.toHttpUrl
import kotlin.math.abs

/*
 * More word-by-word (karaoke-timed) lyric sources, after Prism (github.com/Yigder/Prism,
 * GPL-3.0-or-later): LyricsPlus (Apple / QQ / Musixmatch syllable timings, over volunteer
 * mirrors), NetEase Cloud Music's YRC and KuGou's KRC. Each answer has to be the song asked
 * for — its own title, artist and length — so a near miss never scrolls the wrong words.
 */

private fun JsonElement?.field(name: String): JsonElement? = (this as? JsonObject)?.get(name)
private fun JsonElement?.text(name: String): String? = (field(name) as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
private fun JsonElement?.array(name: String): List<JsonElement> = (field(name) as? JsonArray).orEmpty()
private fun parseJson(body: String?): JsonElement? = body?.let { runCatching { lyricsJson.parseToJsonElement(it) }.getOrNull() }

/** Whether a source's own title, artist and length are the song asked for. */
internal object WordSourceMatch {
    private fun norm(s: String?) = s.orEmpty().lowercase().filter { it.isLetterOrDigit() }

    fun title(wanted: String, theirs: String?): Boolean {
        val a = norm(wanted.forLyricsSearch())
        val b = norm(theirs?.forLyricsSearch())
        if (a.isEmpty() || b.isEmpty()) return false
        return a == b || (a.length >= 4 && b.startsWith(a)) || (b.length >= 4 && a.startsWith(b))
    }

    fun artist(wanted: String, theirs: List<String>): Boolean {
        val mine = wanted.split(Regex("""\s*(?:,|&|\band\b|\bx\b|feat\.?|ft\.?)\s*""", RegexOption.IGNORE_CASE)).map(::norm).filter { it.isNotEmpty() }
        val other = theirs.flatMap { it.split(Regex("""\s*(?:,|&|/|、)\s*""")) }.map(::norm).filter { it.isNotEmpty() }
        if (mine.isEmpty() || other.isEmpty()) return false
        return mine.any { m -> other.any { o -> o == m || o.contains(m) || m.contains(o) } }
    }

    /** Lengths within 4 s, or no length to compare. */
    fun length(wantedMs: Long, theirsMs: Long?): Boolean =
        wantedMs <= 0 || theirsMs == null || theirsMs <= 0 || abs(wantedMs - theirsMs) <= 4_000

    fun fits(title: String, artist: String, durationMs: Long, theirTitle: String?, theirArtists: List<String>, theirMs: Long?) =
        title(title, theirTitle) && artist(artist, theirArtists) && length(durationMs, theirMs)
}

/** Karaoke lines: QRC `[s,d]w(s,d)`, YRC `[s,d](s,d,0)w`, KRC `[s,d]<off,d,0>w` (offsets from the line start). */
internal object KaraokeWordFormat {
    enum class Kind { QRC, YRC, KRC }

    private val lineHead = Regex("""^\[(\d+),(\d+)]""")
    private val qrcTag = Regex("""\((\d+),(\d+)\)""")
    private val yrcTag = Regex("""\((\d+),(\d+),-?\d+\)""")
    private val krcTag = Regex("""<(\d+),(\d+),-?\d+>""")
    private val creditLine = Regex("""^\s*(作词|作曲|编曲|制作人|词|曲|Lyrics by|Composed by|Written by)\s*[:：].*""", RegexOption.IGNORE_CASE)

    fun parse(kind: Kind, body: String): List<LyricLine> {
        val out = mutableListOf<LyricLine>()
        for (raw in body.lines()) {
            val line = raw.trim()
            val head = lineHead.find(line) ?: continue
            val start = head.groupValues[1].toLong()
            val dur = head.groupValues[2].toLong()
            val rest = line.substring(head.range.last + 1)
            val tokens = mutableListOf<Triple<Long, Long, String>>()
            when (kind) {
                Kind.QRC -> {
                    var last = 0
                    for (m in qrcTag.findAll(rest)) {
                        tokens += Triple(m.groupValues[1].toLong(), m.groupValues[2].toLong(), rest.substring(last, m.range.first))
                        last = m.range.last + 1
                    }
                }
                Kind.YRC, Kind.KRC -> {
                    val tags = (if (kind == Kind.YRC) yrcTag else krcTag).findAll(rest).toList()
                    tags.forEachIndexed { i, m ->
                        val text = rest.substring(m.range.last + 1, tags.getOrNull(i + 1)?.range?.first ?: rest.length)
                        val t = m.groupValues[1].toLong() + if (kind == Kind.KRC) start else 0
                        tokens += Triple(t, m.groupValues[2].toLong(), text)
                    }
                }
            }
            if (tokens.isEmpty()) continue
            val words = glue(tokens)
            val text = words.joinToString("") { it.text }.trimEnd()
            if (text.isBlank() || creditLine.matches(text)) continue
            // QQ and KuGou open with a "Title - Artist" card before the song starts.
            if (out.isEmpty() && start < 1_000 && text.contains(" - ")) continue
            out += LyricLine(timeMs = start, text = text, words = trimLast(words), sungUntilMs = start + dur)
        }
        return out
    }

    /** Syllables glued into words; a space (on a syllable or on its own) ends a word. */
    private fun glue(tokens: List<Triple<Long, Long, String>>): List<LyricWord> {
        val words = mutableListOf<LyricWord>()
        val cur = StringBuilder()
        var ws = 0L
        var we = 0L
        fun close(space: Boolean) {
            if (cur.isEmpty()) return
            words += LyricWord(ws, we, if (space) "$cur " else cur.toString())
            cur.setLength(0)
        }
        for ((t, d, text) in tokens) {
            if (text.isEmpty()) continue
            if (text.first().isWhitespace()) close(true)
            val word = text.trim()
            if (word.isNotEmpty()) {
                if (cur.isEmpty()) ws = t
                cur.append(word)
                we = t + d
            }
            if (text.last().isWhitespace()) close(true)
        }
        close(false)
        return words
    }

    /** The line's text is the words joined without the last trailing space. */
    private fun trimLast(words: List<LyricWord>): List<LyricWord> =
        if (words.isEmpty()) words else words.dropLast(1) + words.last().copy(text = words.last().text.trimEnd())

    /** KuGou's KRC files: "krc1", then XOR with a fixed key, then zlib. */
    fun decodeKrc(base64: String): String? = runCatching {
        val bytes = java.util.Base64.getMimeDecoder().decode(base64)
        if (bytes.size < 5 || String(bytes, 0, 4, Charsets.US_ASCII) != "krc1") return null
        val key = intArrayOf(64, 71, 97, 119, 94, 50, 116, 71, 81, 54, 49, 45, 206, 210, 110, 105)
        val data = ByteArray(bytes.size - 4) { i -> (bytes[i + 4].toInt() xor key[i % 16]).toByte() }
        java.util.zip.InflaterInputStream(data.inputStream()).bufferedReader(Charsets.UTF_8).readText().replace("\uFEFF", "")
    }.getOrNull()
}

/** LyricsPlus v2: Apple / QQ / Musixmatch syllable timings, across volunteer mirrors. */
object LyricsPlusLyrics {
    private val mirrors = listOf(
        "https://lyricsplus.binimum.org",
        "https://lyricsplus.prjktla.workers.dev",
        "https://lyricsplus.prjktla.my.id",
        "https://lyricsplus.atomix.one",
        "https://lyricsplus-seven.vercel.app",
        "https://lyrics-plus-backend.vercel.app",
    )
    @Volatile private var goodMirror: String? = null

    suspend fun lyrics(title: String, artist: String, durationMs: Long, album: String?): List<LyricLine>? = withContext(Dispatchers.IO) {
        val hosts = goodMirror?.let { listOf(it) + mirrors.filter { m -> m != it } } ?: mirrors
        for (host in hosts.take(3)) {
            val url = "$host/v2/lyrics/get".toHttpUrl().newBuilder()
                .addQueryParameter("title", title)
                .addQueryParameter("artist", artist)
                .apply {
                    if (durationMs > 0) addQueryParameter("duration", (durationMs / 1000).toString())
                    if (!album.isNullOrBlank()) addQueryParameter("album", album)
                }.build().toString()
            val root = parseJson(lyricsGetWithHeaders(url, emptyMap())) ?: continue
            goodMirror = host
            val meta = root.field("metadata")
            val theirTitle = meta.text("title")
            val theirArtist = meta.text("artist")
            if (theirTitle != null && theirArtist != null &&
                !WordSourceMatch.fits(title, artist, durationMs, theirTitle, listOf(theirArtist), null)
            ) return@withContext null
            return@withContext parse(root).takeIf { it.isNotEmpty() }
        }
        null
    }

    internal fun parse(root: JsonElement): List<LyricLine> {
        if (root.text("type") == "None") return emptyList()
        return root.array("lyrics").mapNotNull { line ->
            val start = line.text("time")?.toLongOrNull() ?: return@mapNotNull null
            val dur = line.text("duration")?.toLongOrNull() ?: 0L
            val syllables = line.array("syllabus").filter { it.text("isBackground") != "true" }
            val tokens = syllables.mapNotNull { syl ->
                val raw = (syl.field("text") as? JsonPrimitive)?.contentOrNull ?: return@mapNotNull null
                val t = syl.text("time")?.toLongOrNull() ?: return@mapNotNull null
                Triple(t, syl.text("duration")?.toLongOrNull() ?: 0L, raw)
            }
            val words = gluedWords(tokens)
            val text = if (words.isNotEmpty()) words.joinToString("") { it.text } else line.text("text").orEmpty()
            if (text.isBlank()) return@mapNotNull null
            LyricLine(timeMs = start, text = text, words = words, sungUntilMs = if (dur > 0) start + dur else null)
        }
    }

    private fun gluedWords(tokens: List<Triple<Long, Long, String>>): List<LyricWord> {
        val words = mutableListOf<LyricWord>()
        val cur = StringBuilder()
        var ws = 0L
        var we = 0L
        for ((t, d, raw) in tokens) {
            if (raw.isBlank()) { if (cur.isNotEmpty()) { words += LyricWord(ws, we, "$cur "); cur.setLength(0) }; continue }
            if (cur.isEmpty()) ws = t
            cur.append(raw.trim())
            we = t + d
            if (raw.last().isWhitespace()) { words += LyricWord(ws, we, "$cur "); cur.setLength(0) }
        }
        if (cur.isNotEmpty()) words += LyricWord(ws, we, cur.toString())
        return if (words.isEmpty()) words else words.dropLast(1) + words.last().copy(text = words.last().text.trimEnd())
    }
}

/** NetEase Cloud Music: word-timed YRC where it has it. */
object NetEaseLyrics {
    private val headers = mapOf("Referer" to "https://music.163.com/")

    suspend fun lyrics(title: String, artist: String, durationMs: Long): List<LyricLine>? = withContext(Dispatchers.IO) {
        val search = "https://music.163.com/api/search/get".toHttpUrl().newBuilder()
            .addQueryParameter("s", "$title $artist").addQueryParameter("type", "1").addQueryParameter("limit", "10")
            .build().toString()
        val songs = parseJson(lyricsGetWithHeaders(search, headers)).field("result").array("songs")
        val matches = songs.filter { s ->
            val names = listOfNotNull(s.text("name")) + s.array("alias").mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
            val artists = s.array("artists").mapNotNull { it.text("name") }
            val ms = s.text("duration")?.toLongOrNull()
            names.any { WordSourceMatch.fits(title, artist, durationMs, it, artists, ms) }
        }.sortedBy { abs((it.text("duration")?.toLongOrNull() ?: 0L) - durationMs) }
        for (song in matches.take(3)) {
            val id = song.text("id") ?: continue
            val url = "https://music.163.com/api/song/lyric".toHttpUrl().newBuilder()
                .addQueryParameter("id", id).addQueryParameter("lv", "1").addQueryParameter("kv", "1")
                .addQueryParameter("yv", "1").addQueryParameter("tv", "-1").build().toString()
            val yrc = parseJson(lyricsGetWithHeaders(url, headers)).field("yrc").text("lyric") ?: continue
            if (!yrc.contains(Regex("""\[\d+,\d+]\("""))) continue
            KaraokeWordFormat.parse(KaraokeWordFormat.Kind.YRC, yrc).takeIf { it.isNotEmpty() }?.let { return@withContext it }
        }
        null
    }
}

/** KuGou: word-timed KRC. */
object KuGouLyrics {
    suspend fun lyrics(title: String, artist: String, durationMs: Long): List<LyricLine>? = withContext(Dispatchers.IO) {
        fun search(keyword: String) = "https://lyrics.kugou.com/search".toHttpUrl().newBuilder()
            .addQueryParameter("ver", "1").addQueryParameter("man", "yes").addQueryParameter("client", "pc")
            .addQueryParameter("keyword", keyword).addQueryParameter("duration", durationMs.toString())
            .addQueryParameter("hash", "").build().toString()
        val candidates = listOf("$artist - $title", "$title - $artist").firstNotNullOfOrNull { keyword ->
            parseJson(lyricsGetWithHeaders(search(keyword), emptyMap())).array("candidates").takeIf { it.isNotEmpty() }
        } ?: return@withContext null
        val fitting = candidates.filter {
            WordSourceMatch.fits(title, artist, durationMs, it.text("song"), listOfNotNull(it.text("singer")), it.text("duration")?.toLongOrNull())
        }.sortedBy { abs((it.text("duration")?.toLongOrNull() ?: 0L) - durationMs) }
        for (best in fitting.take(3)) {
            val id = best.text("id") ?: continue
            val key = best.text("accesskey") ?: continue
            val url = "https://lyrics.kugou.com/download".toHttpUrl().newBuilder()
                .addQueryParameter("fmt", "krc").addQueryParameter("charset", "utf8").addQueryParameter("client", "pc")
                .addQueryParameter("ver", "1").addQueryParameter("id", id).addQueryParameter("accesskey", key).build().toString()
            val content = parseJson(lyricsGetWithHeaders(url, emptyMap())).text("content") ?: continue
            val krc = KaraokeWordFormat.decodeKrc(content)?.takeIf { it.contains(Regex("""\[\d+,\d+]<""")) } ?: continue
            KaraokeWordFormat.parse(KaraokeWordFormat.Kind.KRC, krc).takeIf { it.isNotEmpty() }?.let { return@withContext it }
        }
        null
    }
}
