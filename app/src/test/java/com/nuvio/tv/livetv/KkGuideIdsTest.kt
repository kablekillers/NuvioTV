package com.nuvio.tv.livetv

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class KkGuideIdsTest {
    private val ids = """
        ABC.National.Feed.Pacific.us2
        ABC.National.Feed.us2
        ABC.News.Live.us2
        CBS.Sports.HQ.us2
        CBS.Sports.Network.HD.us2
        CBS.Streaming.SD.East.feed.us2
        CBS.West.us2
        NBC.Chicago.(Live.Stream).us2
        NBC.East.Stream.us2
        NBC.Sports.Boston.HD.us2
        Fox.News.Channel.HD.us2
        FS1.Fox.Sports.1.HD.us2
        ESPN2.(Alternate).us2
        ESPN2.HD.us2
        ESPN.Deportes.HD.us2
        ESPN.HD.us2
        CNN.En.Español.us2
        CNN.HD.us2
        HBO2.HD.us2
        HBO.East.us2
        HBO.(Pacific).us2
        HBO.West.us2
        Disney.Channel.HD.us2
        Disney.Channel.(Pacific).us2
        History.HD.us2
        Military.History.Channel.us2
        Discovery.Channel.HD.us2
        The.Discovery.Channel.HD.(Pacific).us2
        Discovery.Family.Channel.HD.us2
        MTV2:.Music.Television.HD.us2
        MTV.-.Music.Television.HD.(Pacific).us2
        MTV.-.Music.Television.HD.us2
        MTVLIVE.us2
        Teen.Nick.us2
    """.trimIndent().lines()

    @Test
    fun picksTheNationalEastFeed() {
        val m = KkGuideIds.pick(ids)
        assertEquals("ABC.National.Feed.us2", m["ABC"])
        assertEquals("CBS.Streaming.SD.East.feed.us2", m["CBS"])
        assertEquals("NBC.East.Stream.us2", m["NBC"])
        assertEquals("CBS.Sports.Network.HD.us2", m["CBS Sports Network"])
        assertEquals("Fox.News.Channel.HD.us2", m["Fox News"])
        assertEquals("FS1.Fox.Sports.1.HD.us2", m["FS1"])
        assertEquals("ESPN2.HD.us2", m["ESPN2"])
        assertEquals("ESPN.HD.us2", m["ESPN"])
        assertEquals("CNN.HD.us2", m["CNN"])
        assertEquals("HBO.East.us2", m["HBO"])
        assertEquals("HBO2.HD.us2", m["HBO 2"])
        assertEquals("Disney.Channel.HD.us2", m["Disney Channel"])
        assertEquals("History.HD.us2", m["History"])
        assertEquals("Military.History.Channel.us2", m["Military History Channel"])
        assertEquals("Discovery.Channel.HD.us2", m["Discovery Channel"])
        assertEquals("Discovery.Family.Channel.HD.us2", m["Discovery Family"])
        assertEquals("MTV.-.Music.Television.HD.us2", m["MTV"])
        assertEquals("MTV2:.Music.Television.HD.us2", m["MTV2"])
        assertEquals("MTVLIVE.us2", m["MTV Live"])
        assertEquals("Teen.Nick.us2", m["TeenNick"])
        assertFalse(m.values.any { "Pacific" in it || "Español" in it || "Deportes" in it || "Sports.HQ" in it || "News.Live" in it })
    }
}
