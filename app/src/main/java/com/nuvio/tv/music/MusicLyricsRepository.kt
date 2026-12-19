package com.nuvio.tv.music

import com.music.bitchord.data.lyrics.BetterLyrics
import com.music.bitchord.data.lyrics.BiniLyrics
import com.music.bitchord.data.lyrics.KuGouLyrics
import com.music.bitchord.data.lyrics.LyricsPlusLyrics
import com.music.bitchord.data.lyrics.NetEaseLyrics
import com.music.bitchord.data.lyrics.LrcLib
import com.music.bitchord.data.lyrics.LyricLine
import com.music.bitchord.data.lyrics.LyricTiming
import com.music.bitchord.data.lyrics.YouTubeMusicLyrics
import com.music.bitchord.data.lyrics.YouTubeTranscriptLyrics
import com.music.bitchord.data.lyrics.artistForLyricsSearch
import com.music.bitchord.data.lyrics.forLyricsSearch
import com.music.bitchord.data.model.Song
import com.music.bitchord.data.model.durationMillis
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.ConcurrentHashMap

/**
 * Lyrics for a track, trying BitChord's word-synced providers first and falling back to
 * line-synced LRCLIB and YouTube.
 *
 * BiniLyrics and BetterLyrics return Apple Music TTML with per-word timing; LRCLIB is
 * line-synced; YouTube Music's Lyrics tab and transcript are the last resort for tracks the
 * catalogues don't have. All providers are asked concurrently, but answers are taken in that
 * priority order.
 */
object MusicLyricsRepository {
    data class Lyrics(
        val source: String,
        val lines: List<LyricLine>,
        val videoId: String = "",
    ) {
        val hasTiming: Boolean get() = lines.any { it.timeMs > 0L }
        val wordSynced: Boolean get() = lines.any { it.isWordSynced }
    }

    private const val PROVIDER_TIMEOUT_MS = 5_000L
    private const val YOUTUBE_TIMEOUT_MS = 4_000L

    private val cache = ConcurrentHashMap<String, Lyrics>()

    fun cached(videoId: String): Lyrics? = cache[videoId]

    suspend fun lyrics(song: Song): Lyrics? {
        cache[song.videoId]?.let { return it }
        val title = song.title.forLyricsSearch()
        val artist = song.artist.artistForLyricsSearch()
        val durationMs = song.durationMillis()
        val album = song.albumName

        return coroutineScope {
            val bini = async {
                withTimeoutOrNull(PROVIDER_TIMEOUT_MS) {
                    runCatching { BiniLyrics.lyrics(title, artist, durationMs, album) }.getOrNull()?.lines
                }
            }
            val better = async {
                withTimeoutOrNull(PROVIDER_TIMEOUT_MS) {
                    runCatching { BetterLyrics.lyrics(title, artist, durationMs, album) }.getOrNull()
                }
            }
            // More word-by-word sources (after Prism): asked at the same time, used only when the
            // Apple catalogues above have no word timings for the song.
            val lyricsPlus = async {
                withTimeoutOrNull(PROVIDER_TIMEOUT_MS) {
                    runCatching { LyricsPlusLyrics.lyrics(title, artist, durationMs, album) }.getOrNull()
                }
            }
            val netEase = async {
                withTimeoutOrNull(PROVIDER_TIMEOUT_MS) {
                    runCatching { NetEaseLyrics.lyrics(title, artist, durationMs) }.getOrNull()
                }
            }
            val kuGou = async {
                withTimeoutOrNull(PROVIDER_TIMEOUT_MS) {
                    runCatching { KuGouLyrics.lyrics(title, artist, durationMs) }.getOrNull()
                }
            }
            val lrcLib = async {
                withTimeoutOrNull(PROVIDER_TIMEOUT_MS) {
                    runCatching { LrcLib.lyrics(title, artist, durationMs) }.getOrNull()
                }
            }
            val youtubeMusic = async {
                withTimeoutOrNull(YOUTUBE_TIMEOUT_MS) {
                    runCatching { YouTubeMusicLyrics.lyrics(song.videoId) }.getOrNull()
                }
            }
            val youtubeTranscript = async {
                withTimeoutOrNull(YOUTUBE_TIMEOUT_MS) {
                    runCatching { YouTubeTranscriptLyrics.lyrics(song.videoId) }.getOrNull()
                }
            }

            fun found(lines: List<LyricLine>?, source: String): Lyrics? {
                val usable = lines?.takeIf { list ->
                    list.any { it.text.isNotBlank() }
                } ?: return null
                return Lyrics(source, usable, song.videoId).also { cache[song.videoId] = it }
            }

            // Lyrics timed to this very upload (YouTube's own synced lyrics or captions) first,
            // then LRCLIB's: the first that agrees on one steady gap moves the lines by it, so a
            // video with a longer intro than the album copy still lines up.
            suspend fun aligned(lines: List<LyricLine>, source: String, withLrcLib: Boolean): Lyrics? {
                val references = buildList {
                    add(youtubeMusic); add(youtubeTranscript)
                    if (withLrcLib) add(lrcLib)
                }
                for (reference in references) {
                    val ref = reference.await() ?: continue
                    val gap = LyricTiming.offsetAgainst(lines, ref) ?: continue
                    return found(LyricTiming.shifted(lines, -gap), "$source · timing matched")
                }
                return found(lines, source)
            }

            suspend fun wordFound(lines: List<LyricLine>?, source: String): Lyrics? {
                if (lines?.any { it.isWordSynced } != true) return null
                // Word timings that can't be the words' would light the wrong words: try the next source.
                if (!LyricTiming.wordsLookReal(lines)) return null
                return aligned(lines, source, withLrcLib = true)
            }

            val biniLines = bini.await()
            wordFound(biniLines, "Apple Music · BiniLyrics")?.let { return@coroutineScope it }
            val betterLines = better.await()
            wordFound(betterLines, "BetterLyrics")?.let { return@coroutineScope it }
            for ((source, answer) in listOf("LyricsPlus" to lyricsPlus, "NetEase" to netEase, "KuGou" to kuGou)) {
                wordFound(answer.await(), source)?.let { return@coroutineScope it }
            }
            biniLines?.takeIf { l -> l.any { it.text.isNotBlank() } }?.let { return@coroutineScope aligned(it, "Apple Music · BiniLyrics", false) }
            betterLines?.takeIf { l -> l.any { it.text.isNotBlank() } }?.let { return@coroutineScope aligned(it, "BetterLyrics", false) }
            lrcLib.await()?.takeIf { l -> l.any { it.text.isNotBlank() } }?.let { return@coroutineScope aligned(it, "LRCLIB", false) }
            found(youtubeTranscript.await(), "Captions")?.let { return@coroutineScope it }
            found(youtubeMusic.await(), "Music catalogue")?.let { return@coroutineScope it }
            null
        }
    }
}
