package com.music.bitchord.data.lyrics

import org.junit.Test
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue

class WordLyricsSourcesTest {
    @Test
    fun netEaseYrcBecomesTimedWords() {
        val yrc = """
            {"t":0,"c":[{"tx":"作词: "},{"tx":"Someone"}]}
            [12000,2500](12000,400,0)Hello (12400,600,0)there (13000,1500,0)friend
        """.trimIndent()
        val lines = KaraokeWordFormat.parse(KaraokeWordFormat.Kind.YRC, yrc)
        assertEquals(1, lines.size)
        val line = lines.single()
        assertEquals("Hello there friend", line.text)
        assertEquals(listOf("Hello ", "there ", "friend"), line.words.map { it.text })
        assertEquals(12_400L, line.words[1].startMs)
        assertEquals(14_500L, line.words[2].endMs)
        assertTrue(line.isWordSynced)
    }

    @Test
    fun kuGouKrcOffsetsCountFromTheLineStart() {
        val krc = "[ti:Song]\n[0,900]<0,900,0>Song - Artist\n[5000,1000]<0,300,0>Sing <300,700,0>loud"
        val lines = KaraokeWordFormat.parse(KaraokeWordFormat.Kind.KRC, krc)
        assertEquals(listOf("Sing loud"), lines.map { it.text })
        assertEquals(5_300L, lines.single().words[1].startMs)
    }

    @Test
    fun lyricsPlusSyllablesAreGluedIntoWords() {
        val body = """{"type":"Word","lyrics":[{"time":1000,"duration":2000,"text":"Never enough",
            "syllabus":[{"time":1000,"duration":300,"text":"Ne"},{"time":1300,"duration":200,"text":"ver "},
            {"time":1500,"duration":500,"text":"e"},{"time":2000,"duration":1000,"text":"nough"},
            {"time":2100,"duration":500,"text":"(ooh)","isBackground":true}]}]}"""
        val lines = LyricsPlusLyrics.parse(lyricsJson.parseToJsonElement(body))
        val line = lines.single()
        assertEquals("Never enough", line.text)
        assertEquals(listOf("Never ", "enough"), line.words.map { it.text })
        assertEquals(1_500L, line.words[1].startMs)
        assertEquals(3_000L, line.words[1].endMs)
    }

    @Test
    fun onlyTheRightSongIsTaken() {
        assertTrue(WordSourceMatch.fits("Blinding Lights", "The Weeknd", 200_000, "Blinding Lights", listOf("The Weeknd"), 201_500))
        assertFalse(WordSourceMatch.fits("Blinding Lights", "The Weeknd", 200_000, "Blinding Lights", listOf("Some Cover Band"), 200_000))
        assertFalse(WordSourceMatch.fits("Blinding Lights", "The Weeknd", 200_000, "Blinding Lights", listOf("The Weeknd"), 260_000))
        assertTrue(WordSourceMatch.fits("Dracula", "Tame Impala, JENNIE", 0, "Dracula", listOf("Tame Impala"), null))
    }
}
