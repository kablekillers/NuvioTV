package com.music.bitchord.data.lyrics

import org.junit.Test
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue

class LyricTimingTest {
    private val texts = listOf(
        "I been running through the night", "Looking for the morning light", "Every road leads back to you",
        "Nothing else I'd rather do", "Hold me close and don't let go", "This is all I need to know",
        "Under city lights we shine", "Tell me that you're always mine",
    )

    private fun words(line: String, start: Long) = line.split(" ").mapIndexed { i, w ->
        LyricWord(start + i * 300L + i * 17L, start + i * 300L + i * 17L + 250L, if (i < line.split(" ").lastIndex) "$w " else w)
    }

    @Test
    fun earlyWordLyricsAreMovedToTheUploadsTiming() {
        // The word copy is timed to an album version; this upload has a 6 s longer intro.
        val album = texts.mapIndexed { i, t -> LyricLine(timeMs = 10_000L + i * 4_000L, text = t, words = words(t, 10_000L + i * 4_000L)) }
        val upload = texts.mapIndexed { i, t -> LyricLine(timeMs = 16_000L + i * 4_000L, text = t) }
        val gap = LyricTiming.offsetAgainst(album, upload)
        assertEquals(-6_000L, gap)
        val fixed = LyricTiming.shifted(album, -gap!!)
        assertEquals(16_000L, fixed.first().timeMs)
        assertEquals(16_000L, fixed.first().words.first().startMs)
    }

    @Test
    fun smallGapsAndDifferentSongsAreLeftAlone() {
        val a = texts.mapIndexed { i, t -> LyricLine(timeMs = 10_000L + i * 4_000L, text = t) }
        val nearly = texts.mapIndexed { i, t -> LyricLine(timeMs = 10_200L + i * 4_000L, text = t) }
        assertNull(LyricTiming.offsetAgainst(a, nearly))
        val other = texts.reversed().mapIndexed { i, t -> LyricLine(timeMs = 50_000L + i * 1_000L, text = "$t again and again") }
        assertNull(LyricTiming.offsetAgainst(a, other))
    }

    @Test
    fun evenlySharedOutTimingsAreNotRealWordTimings() {
        val fake = texts.mapIndexed { i, t ->
            val start = 10_000L + i * 4_000L
            val ws = t.split(" ")
            LyricLine(timeMs = start, text = t, words = ws.mapIndexed { j, w -> LyricWord(start + j * 500L, start + (j + 1) * 500L, w) })
        }
        assertFalse(LyricTiming.wordsLookReal(fake))
        val real = texts.mapIndexed { i, t -> LyricLine(timeMs = 10_000L + i * 4_000L, text = t, words = words(t, 10_000L + i * 4_000L)) }
        assertTrue(LyricTiming.wordsLookReal(real))
    }
}
