package com.nuvio.tv.livetv

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class KkIptvOrgTest {
    private val sample = """
        #EXTM3U x-tvg-url="https://epg.example/guide.xml.gz"
        #EXTINF:-1 tvg-id="ABC.us" tvg-logo="https://logo/abc.png" group-title="General",ABC KERO-TV (1080p)
        https://example.com/abc-kero.m3u8
        #EXTINF:-1 tvg-id="ABC.us" group-title="General",ABC (1080p)
        https://example.com/abc.m3u8
        #EXTINF:-1 group-title="News",ABC News Live (1080p)
        https://example.com/abcnews.m3u8
        #EXTINF:-1 group-title="Entertainment",TBS (720p) [Geo-blocked]
        https://example.com/tbs-geo.m3u8
        #EXTINF:-1 group-title="Entertainment",TBS West (720p)
        https://example.com/tbs-west.m3u8
        #EXTINF:-1 group-title="Sports",ESPN (United States) HD (720p)
        #EXTVLCOPT:http-user-agent=Mozilla/5.0
        https://example.com/espn.m3u8
        #EXTINF:-1 group-title="Religious",3ABN English (720p)
        https://example.com/3abn.m3u8
        #EXTINF:-1 group-title="Movies",Comedy Central Pluto TV
        https://example.com/cc-pluto.m3u8
    """.trimIndent()

    @Test
    fun keepsOnlyLineupChannelsBestFirst() {
        val links = KkIptvOrg.parse(sample)
        assertEquals(setOf("ABC", "TBS", "ESPN"), links.keys)
        // The national feed before the local station.
        assertEquals("https://example.com/abc.m3u8", links["ABC"]!!.first().url)
        assertEquals("https://logo/abc.png", links["ABC"]!!.last().logo)
        // Not geo-blocked before geo-blocked.
        assertEquals("https://example.com/tbs-west.m3u8", links["TBS"]!!.first().url)
        assertEquals(mapOf("User-Agent" to "Mozilla/5.0"), links["ESPN"]!!.first().headers)
    }

    @Test
    fun spinOffsAreNotTheRealChannel() {
        assertNull(KkIptvOrg.matchCore("ABC News Live (1080p)"))
        assertNull(KkIptvOrg.matchCore("Comedy Central Pluto TV"))
        assertNull(KkIptvOrg.matchCore("CBS Sports HQ (720p)"))
        assertEquals("FOX", KkIptvOrg.matchCore("Fox (United States) KCPQ (1080p)")?.name)
        assertEquals("The CW", KkIptvOrg.matchCore("The CW KWCH-DT (1080p) [Geo-blocked]")?.name)
        assertEquals("E!", KkIptvOrg.matchCore("E! East (1080p)")?.name)
        assertTrue(KkIptvOrg.parse("#EXTM3U\n").isEmpty())
        assertFalse(KkIptvOrg.parse(sample).containsKey("Comedy Central"))
    }
}
