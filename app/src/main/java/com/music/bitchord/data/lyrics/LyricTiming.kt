package com.music.bitchord.data.lyrics

import java.text.Normalizer
import kotlin.math.abs

/**
 * Lines word-timed lyrics up with the copy of the song that is actually playing
 * (after Prism's WordTiming, github.com/Yigder/Prism, GPL-3.0-or-later).
 *
 * Word sources are timed to Apple's / the label's copy of a song. A YouTube upload can start sooner
 * or later (a longer intro, another master), so every line shows early or late by the same amount.
 * Lyrics timed to this very upload (YouTube Music's own synced lyrics or its captions), or LRCLIB's,
 * show the difference: when their lines agree on one steady gap, the words are moved by it.
 * Word timings that can't be the words' (shared out evenly, or outside their own line) are dropped
 * so the line timing is used instead.
 */
object LyricTiming {
    private const val MIN_MATCHES = 6
    private const val MIN_MATCHED_SHARE = 0.4
    private const val MAX_SPREAD_MS = 250L
    /** Line-timed lyrics are stamped a little early on purpose; smaller gaps are left alone. */
    const val MIN_SHIFT_MS = 400L
    /** A bigger gap isn't the same recording. */
    const val MAX_SHIFT_MS = 45_000L
    private const val LOOK_AHEAD = 4

    /**
     * How much later [words]' lines come than the same lines in [reference]; null when they don't
     * agree on one steady difference of at least [MIN_SHIFT_MS].
     */
    fun offsetAgainst(words: List<LyricLine>, reference: List<LyricLine>): Long? {
        val mine = words.filter { !it.isGap && it.timeMs >= 0 && key(it.text).isNotEmpty() }
        val theirs = reference.filter { !it.isGap && it.timeMs > 0 && key(it.text).isNotEmpty() }
        if (mine.size < MIN_MATCHES || theirs.size < MIN_MATCHES) return null
        // A reference with no real timing (every line on one stamp) says nothing.
        if (theirs.map { it.timeMs }.distinct().size < MIN_MATCHES) return null
        val diffs = ArrayList<Long>()
        var from = 0
        for (line in mine) {
            val k = key(line.text)
            val at = (from until minOf(theirs.size, from + LOOK_AHEAD)).firstOrNull { same(k, key(theirs[it].text)) } ?: continue
            diffs += line.timeMs - theirs[at].timeMs
            from = at + 1
        }
        if (diffs.size < MIN_MATCHES || diffs.size < mine.size * MIN_MATCHED_SHARE) return null
        val m = median(diffs)
        val spread = median(diffs.map { abs(it - m) })
        if (spread > MAX_SPREAD_MS || abs(m) < MIN_SHIFT_MS || abs(m) > MAX_SHIFT_MS) return null
        return m
    }

    /** [lines] moved [byMs] later (earlier when negative), with their words, syllables and background vocals. */
    fun shifted(lines: List<LyricLine>, byMs: Long): List<LyricLine> {
        if (byMs == 0L) return lines
        fun t(ms: Long) = (ms + byMs).coerceAtLeast(0)
        fun move(line: LyricLine): LyricLine = line.copy(
            timeMs = t(line.timeMs),
            sungUntilMs = line.sungUntilMs?.let(::t),
            words = line.words.map { w ->
                w.copy(startMs = t(w.startMs), endMs = t(w.endMs), syllables = w.syllables.map { it.copy(startMs = t(it.startMs), endMs = t(it.endMs)) })
            },
            background = line.background?.let(::move),
            timingSource = line.timingSource?.let(::move),
        )
        return lines.map(::move)
    }

    /** False when a set's word timings can't be the words' (most lines shared out evenly or out of order). */
    fun wordsLookReal(lines: List<LyricLine>): Boolean {
        val timed = lines.filter { !it.isGap && it.words.size >= 3 }
        if (timed.size < 3) return true
        val bad = timed.count { line ->
            val lengths = line.words.map { it.endMs - it.startMs }
            val even = lengths.all { it > 0 } && lengths.max() - lengths.min() <= 2 &&
                line.words.zipWithNext().all { (a, b) -> abs(b.startMs - a.endMs) <= 2 }
            val backwards = line.words.zipWithNext().any { (a, b) -> b.startMs < a.startMs - 50 }
            even || backwards
        }
        return bad.toDouble() / timed.size < 0.5
    }

    private fun key(text: String): List<String> =
        Normalizer.normalize(text.lowercase(), Normalizer.Form.NFD).replace(ACCENTS, "").split(NOT_WORD).filter { it.isNotEmpty() }

    private fun same(a: List<String>, b: List<String>): Boolean {
        if (a == b) return true
        if (a.size < 3 || b.size < 3) return false
        val shared = a.toSet().intersect(b.toSet()).size
        return shared >= 0.8 * maxOf(a.toSet().size, b.toSet().size)
    }

    private fun median(values: List<Long>): Long {
        val s = values.sorted()
        return if (s.size % 2 == 1) s[s.size / 2] else (s[s.size / 2 - 1] + s[s.size / 2]) / 2
    }

    private val ACCENTS = Regex("\\p{InCombiningDiacriticalMarks}+")
    private val NOT_WORD = Regex("[^\\p{L}\\p{N}]+")
}
