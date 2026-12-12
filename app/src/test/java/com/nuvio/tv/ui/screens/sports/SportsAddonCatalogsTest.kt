package com.nuvio.tv.ui.screens.sports

import com.nuvio.tv.domain.model.Addon
import com.nuvio.tv.domain.model.AddonResource
import com.nuvio.tv.domain.model.CatalogDescriptor
import com.nuvio.tv.domain.model.ContentType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SportsAddonCatalogsTest {
    @Test
    fun discoversEventCatalogsForTheAdditionalProviders() {
        val providers = listOf(
            addon("org.nebulastreams.sports", "Nebula Sports", catalog("events", "sports")),
            addon("example.pencari", "Pencari Sports", catalog("live", "tv")),
            addon("com.sleeyax.dlive-addon", "Tennis Channel", catalog("dlive_catalog", "tv", "Tennis")),
        )

        providers.forEach { addon ->
            val route = SportsAddonCatalogs.routes(addon, SportsLeague.NBA).single()
            assertEquals(addon.catalogs.single().apiType, route.apiType)
            assertEquals(addon.catalogs.single().id, route.id)
            assertTrue(SportsAddonCatalogs.routes(addon.copy(enabled = false), SportsLeague.NBA).isEmpty())
        }
    }

    @Test
    fun penguPlayUsesItsCuratedListsOnly() {
        val addon = addon(
            "com.penguplay", "PenguPlay",
            catalog("pp-live-league-nba", "tv"), catalog("pp-live-basketball", "tv"),
            catalog("pp-live-live-now", "tv"), catalog("pp-live-channels", "tv"),
            catalog("pp-live-ppv", "tv"), catalog("pp-live-league-nfl", "tv"),
        )
        val ids = SportsAddonCatalogs.routes(addon, SportsLeague.NBA).map { it.id }
        assertTrue("pp-live-league-nba" in ids)
        assertTrue("pp-live-ppv" !in ids)
        assertTrue("pp-live-league-nfl" !in ids)
        assertTrue(SportsAddonCatalogs.routes(addon, SportsLeague.NBA, replays = true).isEmpty())
    }

    @Test
    fun plavioUsesOnlyTheSportsListsAndLiveNow() {
        val nfl = catalog("plaviohd-live-american-football", "tv", "American Football")
        val liveNow = catalog("plaviohd-live-tv", "tv", "Live Now")
        val channels = catalog("plaviohd-live-sportsfree-channels", "tv", "SportsFree Channels")
        val plutoNews = catalog("plaviohd-live-pluto-news", "tv", "Pluto TV News")
        val plavio = addon(
            "community.plaviohd.private", "PlavioLive",
            liveNow, catalog("plaviohd-cricket", "tv", "Cricket"), nfl,
            catalog("plaviohd-live-basketball", "tv", "Basketball"), channels, plutoNews,
        )
        assertTrue(SportsAddonCatalogs.isPlavio(plavio))
        val routes = SportsAddonCatalogs.routes(plavio, SportsLeague.NFL)
        assertTrue(nfl in routes && liveNow in routes && channels in routes)
        assertTrue(plutoNews !in routes && routes.none { it.id == "plaviohd-cricket" || it.id == "plaviohd-live-basketball" })
        assertEquals(listOf(channels, plutoNews), SportsAddonCatalogs.plavioChannelLists(plavio))
        assertTrue(SportsAddonCatalogs.isPlavioUsList(plutoNews))
        assertTrue(SportsAddonCatalogs.routes(plavio, SportsLeague.NFL, replays = true).isEmpty())
    }

    @Test
    fun plavioWithoutPlavioCatalogIdsUsesTheGeneralRules() {
        // Its catalog doesn't start with "plavio…-", so it isn't treated as the curated Plavio layout.
        val sportsChannels = catalog("sports-channels", "channel", "Sports Channels")
        val plavio = addon("org.plavio.live", "Plavio Live", sportsChannels)
        val other = addon("example.pencari", "Pencari Live", sportsChannels)
        assertFalse(SportsAddonCatalogs.isPlavio(plavio))
        assertEquals(
            SportsAddonCatalogs.routes(other, SportsLeague.NBA).map { it.id },
            SportsAddonCatalogs.routes(plavio, SportsLeague.NBA).map { it.id },
        )
    }

    @Test
    fun separatesLiveAndReplayCatalogsAndExcludesMovies() {
        val addon = addon(
            "org.nebulastreams.sports", "Nebula Sports",
            catalog("live", "sports"), catalog("nba-replays", "sports"), catalog("sports-films", "movie"),
        )

        assertEquals(listOf("live"), SportsAddonCatalogs.routes(addon, SportsLeague.NBA).map { it.id })
        assertEquals(
            listOf("nba-replays"),
            SportsAddonCatalogs.routes(addon, SportsLeague.NBA, replays = true).map { it.id },
        )
    }

    @Test
    fun preservesCurrentLeagueCatalogs() {
        val addon = addon(
            SportsAddonCatalogs.SPORTS_STREAMS, "Sports Streams",
            catalog("sports_basketball", "sport"), catalog("sports_live", "sport"), catalog("sports_hockey", "sport"),
        )

        assertEquals(
            listOf("sports_basketball", "sports_live"),
            SportsAddonCatalogs.routes(addon, SportsLeague.NBA).map { it.id },
        )
    }

    @Test
    fun newSportsKeepSpecificCatalogsAndUseGeneralCatalogsOnlyWithSchedules() {
        val addon = addon(
            "community.sports.fly", "Sports Streams",
            catalog("sports_live", "sport"), catalog("sports_basketball", "sport"),
            catalog("sports_tennis", "sport"), catalog("sports_golf", "sport"),
            catalog("sports_motor_sports", "sport"), catalog("sports_darts", "sport"),
        )
        assertEquals(listOf("sports_live", "sports_basketball"), SportsAddonCatalogs.routes(addon, SportsLeague.COLLEGE_BASKETBALL).map { it.id })
        assertEquals(listOf("sports_live", "sports_tennis"), SportsAddonCatalogs.routes(addon, SportsLeague.TENNIS).map { it.id })
        assertEquals(listOf("sports_live", "sports_golf"), SportsAddonCatalogs.routes(addon, SportsLeague.PGA).map { it.id })
    }

    private fun catalog(id: String, type: String, name: String = id) =
        CatalogDescriptor(type = ContentType.fromString(type), rawType = type, id = id, name = name)

    private fun addon(id: String, name: String, vararg catalogs: CatalogDescriptor) = Addon(
        id = id,
        name = name,
        version = "1.0.0",
        description = null,
        logo = null,
        baseUrl = "https://example.com",
        catalogs = catalogs.toList(),
        types = emptyList(),
        resources = listOf(AddonResource("stream", catalogs.map { it.apiType }, null))
    )
}
