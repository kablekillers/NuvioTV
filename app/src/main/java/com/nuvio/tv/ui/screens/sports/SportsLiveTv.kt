package com.nuvio.tv.ui.screens.sports

import com.nuvio.tv.core.network.NetworkResult
import com.nuvio.tv.domain.model.Addon
import com.nuvio.tv.domain.model.CatalogDescriptor
import com.nuvio.tv.domain.model.MetaPreview
import com.nuvio.tv.domain.repository.AddonRepository
import com.nuvio.tv.domain.repository.CatalogRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import javax.inject.Inject

/** One US sports channel (e.g. "ESPN2") with every add-on link found for it. */
data class SportsTvChannel(val name: String, val sources: List<SportsCatalogMatch>)

/** One live event with every add-on link found for it, grouped by sport. */
data class SportsLiveEvent(val title: String, val sport: String, val sources: List<SportsCatalogMatch>)

/**
 * Same as Kable Killers Mobile. Sweeps every enabled add-on's live TV and live event lists:
 *  - US / English sports channels (ESPN, ESPN2, FS1, NFL Network…), with
 *    foreign feeds ("SA| ESPN 1", "CO| CLARO-ESPN2", "ESPN Deportes") left out.
 *  - Live events (any sport), merged across add-ons by title.
 */
class SportsLiveTv @Inject constructor(
    private val addonRepository: AddonRepository,
    private val catalogRepository: CatalogRepository,
) {
    private class Found(val match: SportsCatalogMatch, val item: MetaPreview, val catalogLabel: String)

    private suspend fun enabledAddons(): List<Addon> =
        addonRepository.getInstalledAddons().first().filter { it.enabled && !SportsAddonPriority.hiddenFromHub(it) }

    private fun liveCatalogs(addon: Addon, label: Regex): List<CatalogDescriptor> =
        // PenguPlay: only its event lists, or its two clean channel lists, never its ~190 groups.
        if (SportsAddonCatalogs.isPenguPlay(addon)) {
            val ids = if (label === eventLabel) SportsAddonCatalogs.penguEventLists
            else SportsAddonCatalogs.penguChannelLists.take(2)
            ids.mapNotNull { id -> addon.catalogs.firstOrNull { it.id == id } }
        } else if (SportsAddonCatalogs.isPlavio(addon) &&
            (SportsAddonCatalogs.plavioEventLists(addon) + SportsAddonCatalogs.plavioSportsChannelLists(addon)).isNotEmpty()
        ) {
            // Plavio: its live-now game lists, or its sports channel lists, not its ~40 groups.
            if (label === eventLabel) SportsAddonCatalogs.plavioEventLists(addon)
            else SportsAddonCatalogs.plavioSportsChannelLists(addon)
        } else addon.catalogs.filter { catalog ->
            val text = "${catalog.id} ${catalog.name}"
            catalog.apiType in liveTypes && !replayLabel.containsMatchIn(text) && label.containsMatchIn(text) &&
                addon.resources.any { it.name == "stream" && (it.types.isEmpty() || catalog.apiType in it.types) }
        }.take(12)

    /** Every page we're allowed to ask for (up to [maxPages]); catalogs that page via "skip". */
    private suspend fun pages(
        addon: Addon,
        catalog: CatalogDescriptor,
        search: String?,
        genre: String?,
        maxPages: Int,
    ): List<MetaPreview> {
        val canPage = search == null && catalog.extra.any { it.name == "skip" }
        val skipRequired = catalog.extra.any { it.name == "skip" && it.isRequired }
        val items = mutableListOf<MetaPreview>()
        var skip: Int? = if (skipRequired) 0 else null
        repeat(if (canPage) maxPages else 1) {
            val page = requests.withPermit {
                withTimeoutOrNull(15_000) {
                    try {
                        val response = catalogRepository.getCatalog(
                            addonBaseUrl = addon.baseUrl,
                            addonId = addon.id,
                            addonName = addon.displayName,
                            catalogId = catalog.id,
                            catalogName = catalog.name,
                            type = catalog.apiType,
                            extraArgs = buildMap {
                                genre?.let { put("genre", it) }
                                search?.let { put("search", it) }
                                skip?.let { put("skip", it.toString()) }
                            },
                        ).first { it !is NetworkResult.Loading }
                        (response as? NetworkResult.Success)?.data?.items
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        null
                    }
                }
            } ?: return items
            items += page
            if (page.size < 20) return items
            skip = (skip ?: 0) + page.size
        }
        return items
    }

    private suspend fun sweep(
        label: Regex,
        queries: List<String>,
        maxPages: Int,
        allGenres: Boolean = false,
        keep: (MetaPreview) -> Boolean,
    ): List<Found> = withContext(Dispatchers.Default) {
        val jobs = enabledAddons().flatMap { addon ->
            liveCatalogs(addon, label).map { catalog ->
                async {
                    val required = catalog.extra.filter { it.isRequired }
                    if (required.any { it.name !in setOf("search", "genre", "skip") }) return@async emptyList()
                    val genres: List<String?> = catalog.extra.firstOrNull { it.isRequired && it.name == "genre" }?.let { genre ->
                        val options = genre.options.orEmpty()
                        val picked = options.filter {
                            Regex("all|sport|live|event|usa?|united", RegexOption.IGNORE_CASE).containsMatchIn(it)
                        }.take(2)
                        // Event lists split by sport (Soccer, Basketball…): ask each one.
                        if (picked.isEmpty() && allGenres) options.take(10) else picked
                    } ?: listOf(null)
                    if (genres.isEmpty()) return@async emptyList()
                    val searches: List<String?> = if (required.any { it.name == "search" }) queries else listOf(null)
                    genres.flatMap { genre -> searches.map { genre to it } }
                        .map { (genre, search) -> async { pages(addon, catalog, search, genre, maxPages) } }
                        .awaitAll().flatten()
                        .distinctBy { it.apiType to it.id }
                        .filter { SportsAddonCatalogs.supportsStream(addon, it.apiType, it.id) && keep(it) }
                        .map {
                            Found(
                                SportsCatalogMatch(addon, catalog.id, it.apiType, it.id, it.name, 100, SportsContentKind.EVENT),
                                it,
                                "${catalog.id.replace('_', ' ')} ${catalog.name}",
                            )
                        }
                }
            }
        }
        jobs.awaitAll().flatten().distinctBy { Triple(it.match.addon.baseUrl, it.match.contentType, it.match.streamId) }
    }

    fun peekChannels(): List<SportsTvChannel>? =
        channelCache?.takeIf { System.currentTimeMillis() - it.first < TTL_MILLIS }?.second

    fun peekEvents(): List<SportsLiveEvent>? =
        eventCache?.takeIf { System.currentTimeMillis() - it.first < TTL_MILLIS }?.second

    suspend fun usChannels(force: Boolean = false): List<SportsTvChannel> {
        if (!force) peekChannels()?.let { return it }
        val found = sweep(
            label = channelLabel,
            queries = listOf("ESPN", "ESPN2", "FS1", "TNT", "NFL Network", "NBA TV", "MLB Network", "CBS Sports"),
            maxPages = 6,
        ) { item -> usChannelName(item.name) != null }
        val channels = found.map { it.match }.groupBy { usChannelName(it.title)!! }
            .map { (name, sources) -> SportsTvChannel(name, sources.sortedWith(compareBy({ it.priority() }, { it.addon.displayName }))) }
            .sortedBy { channelOrder[it.name] ?: Int.MAX_VALUE }
        if (channels.isNotEmpty()) channelCache = System.currentTimeMillis() to channels
        return channels
    }

    suspend fun liveEvents(force: Boolean = false): List<SportsLiveEvent> {
        if (!force) peekEvents()?.let { return it }
        val found = sweep(
            label = eventLabel,
            queries = listOf("live", "vs"),
            maxPages = 4,
            allGenres = true,
        ) { item -> usChannelName(item.name) == null && !replayLabel.containsMatchIn(item.name) }
        val sportOrder = sportWords.mapIndexed { i, (name, _) -> name to i }.toMap()
        val events = found.groupBy { eventKey(it.item.name) }
            .filterKeys { it.length >= 4 }
            .mapNotNull { (_, group) ->
                val ordered = group.sortedBy { it.match.priority() }
                // Any add-on naming the sport decides it; non-American sports are left out.
                val sports = group.map { sportOf(it.item, it.catalogLabel) }
                if (sports.any { it == null } && sports.none { it != null && it != "More Events" }) return@mapNotNull null
                val sport = sports.firstOrNull { it != null && it != "More Events" } ?: "More Events"
                SportsLiveEvent(ordered.first().item.name.trim(), sport, ordered.map { it.match })
            }
            // Within a sport: events carried by a premium add-on first, then the most links.
            .sortedWith(
                compareBy(
                    { sportOrder[it.sport] ?: Int.MAX_VALUE },
                    { it.sources.first().priority() },
                    { -it.sources.size },
                    { it.title },
                ),
            )
        if (events.isNotEmpty()) eventCache = System.currentTimeMillis() to events
        return events
    }

    companion object {
        private const val TTL_MILLIS = 3 * 60_000L
        @Volatile private var channelCache: Pair<Long, List<SportsTvChannel>>? = null
        @Volatile private var eventCache: Pair<Long, List<SportsLiveEvent>>? = null
        private val requests = Semaphore(8)

        private fun SportsCatalogMatch.priority() = SportsAddonPriority.rank(addon.displayName, addon.name, addon.id)

        private val eventLabel = Regex("""\b(events?|live\s*now|live\s*sports?|live\s*events?|matches|fixtures|ppv|games?)\b""", RegexOption.IGNORE_CASE)
        private val channelLabel = Regex("""\b(tv|channels?|live|iptv|24\s*/?\s*7|sports?|usa?|united states|america|en|english)\b""", RegexOption.IGNORE_CASE)
        private val liveTypes = setOf("tv", "sport", "sports", "channel", "livetv", "live-tv", "live_tv", "events", "event")
        private val replayLabel = Regex("""replays?|highlights?|recaps?|vod""", RegexOption.IGNORE_CASE)

    /** Display name to compact names that mean that channel, in display order. */
    private val usChannelTable: List<Pair<String, List<String>>> = listOf(
        "ESPN" to listOf("espn", "espnusa", "espnus", "espnuhd", "espn4k"),
        "ESPN2" to listOf("espn2", "espntwo"),
        "ESPNU" to listOf("espnu", "espncollege"),
        "ESPNews" to listOf("espnews", "espnnews"),
        "ACC Network" to listOf("accnetwork", "accn"),
        "SEC Network" to listOf("secnetwork", "secn"),
        "Big Ten Network" to listOf("bigtennetwork", "btn", "b1g", "bignetwork"),
        "FOX" to listOf("fox", "foxusa", "foxnetwork"),
        "FS1" to listOf("fs1", "foxsports1"),
        "FS2" to listOf("fs2", "foxsports2"),
        "CBS" to listOf("cbs", "cbsusa"),
        "CBS Sports Network" to listOf("cbssportsnetwork", "cbssn", "cbssports"),
        "NBC" to listOf("nbc", "nbcusa"),
        "NBC Sports" to listOf("nbcsports", "nbcsn"),
        "ABC" to listOf("abc", "abcusa"),
        "TNT" to listOf("tnt", "tntsports", "tntusa"),
        "TBS" to listOf("tbs"),
        "truTV" to listOf("trutv"),
        "NFL Network" to listOf("nflnetwork", "nfln", "nflchannel"),
        "NFL RedZone" to listOf("nflredzone", "redzone", "redzonenfl"),
        "NBA TV" to listOf("nbatv"),
        "MLB Network" to listOf("mlbnetwork", "mlbn"),
        "NHL Network" to listOf("nhlnetwork", "nhln"),
        "Golf Channel" to listOf("golfchannel"),
        "Tennis Channel" to listOf("tennischannel"),
        "Fox Soccer Plus" to listOf("foxsoccerplus", "foxsoccer"),
        "beIN Sports USA" to listOf("beinsportsusa", "beinusa"),
        "SportsNet New York" to listOf("sny", "sportsnetnewyork"),
        "YES Network" to listOf("yesnetwork"),
        "Marquee Sports" to listOf("marquee", "marqueesports"),
        "Bally / FanDuel Sports" to listOf("ballysports", "fanduelsports", "fanduelsportsnetwork"),
    )
    private val aliasToChannel: Map<String, String> =
        usChannelTable.flatMap { (name, aliases) -> aliases.map { it to name } }.toMap()
    private val channelOrder = usChannelTable.mapIndexed { index, (name, _) -> name to index }.toMap()

    // Region tags allowed in front of a channel ("US| ESPN", "USA: FS1", "EN - ESPN2").
    private val usTags = setOf("us", "usa", "en", "eng", "english", "na", "4k", "uhd", "fhd", "hd", "sd", "hevc", "vip", "24 7", "247")
    // Foreign / Spanish feeds of US-named channels.
    private val foreign = Regex(
        """\b(claro|deportes|latam|latino|latin|mexico|méxico|mx|brasil|brazil|argentina|colombia|chile|peru|caribe|caribbean|africa|españa|espana|spain|arabia|mena|india|canada|australia|nz|uk|ireland|portugal|france|italia|deutsch|nederland|netherlands|holland|español|espanol|spanish|sur|norte)\b""",
        RegexOption.IGNORE_CASE,
    )
    private val excluded = Regex("""\b(news|replays?|highlights?|recaps?|radio|weather)\b""", RegexOption.IGNORE_CASE)
    private val quality = setOf("hd", "fhd", "uhd", "sd", "4k", "hevc", "1080p", "720p", "backup", "alt", "east", "west", "live", "tv", "channel", "us", "usa", "feed")

    /** The US channel this item is, or null (foreign feed, news, not a known channel). */
    internal fun usChannelName(title: String): String? {
        val raw = title.trim()
        if (excluded.containsMatchIn(raw)) return null
        // "SA| ESPN 1 HD", "CO|CLARO-ESPN2", "MX: FOX Sports" -> tag before | or :
        val tagMatch = Regex("""^\s*[\[(]?([A-Za-z0-9 ]{1,8})[\])]?\s*[|:]\s*(.+)$""").find(raw)
        val name = if (tagMatch != null) {
            val tag = tagMatch.groupValues[1].trim().lowercase()
            if (tag !in usTags) return null
            tagMatch.groupValues[2]
        } else raw
        if (foreign.containsMatchIn(name)) return null
        val words = name.lowercase().replace("+", " plus").split(Regex("[^a-z0-9]+")).filter { it.isNotBlank() }
        // Longest run of words that spells a channel: "ESPN 2" -> espn2, "Fox Sports 1" -> foxsports1.
        var best: Pair<Int, String>? = null
        for (start in words.indices) {
            for (end in minOf(words.size, start + 4) - 1 downTo start) {
                val run = words.subList(start, end + 1).joinToString("")
                val channel = aliasToChannel[run] ?: continue
                // "ESPN 1" / "TNT Sports 1" style numbering is a foreign feed (Africa, UK…).
                // Local stations ("FOX 5 New York") are fine.
                val next = words.getOrNull(end + 1)
                if (next != null && next.all(Char::isDigit) && run in setOf("espn", "tnt", "tntsports")) break
                val length = end - start + 1
                if (best == null || length > best.first) best = length to channel
                break
            }
        }
        val channel = best?.second ?: return null
        // A local station needs nothing but the network plus quality / region words:
        // "FOX" yes, "FOX 5 New York" yes (that's a FOX affiliate), "Fox Life" no.
        if (channel in setOf("FOX", "CBS", "NBC", "ABC")) {
            val others = words.filterNot { it in quality || it.all(Char::isDigit) || it == channel.lowercase() }
            if (others.size > 3) return null
        }
        return channel
    }

    // American-list sports only (same list as the Sports Hub tabs). Order = order shown.
    private val sportWords = listOf(
        "Football" to Regex("""\b(nfl|american football|college football|ncaaf|cfb|redzone)\b""", RegexOption.IGNORE_CASE),
        "Basketball" to Regex("""\b(basketball|nba|wnba|ncaab|ncaam|ncaaw)\b""", RegexOption.IGNORE_CASE),
        "Baseball" to Regex("""\b(baseball|mlb)\b""", RegexOption.IGNORE_CASE),
        "Hockey" to Regex("""\b(hockey|nhl)\b""", RegexOption.IGNORE_CASE),
        "Boxing / MMA / UFC" to Regex("""\b(ufc|mma|boxing|fight night|fights?|bellator|pfl)\b""", RegexOption.IGNORE_CASE),
        "WWE" to Regex("""\b(wwe|wrestling|raw|smackdown|nxt)\b""", RegexOption.IGNORE_CASE),
        "Racing" to Regex("""\b(f1|formula 1|formula one|nascar|indycar|indy 500)\b""", RegexOption.IGNORE_CASE),
        "Tennis" to Regex("""\b(tennis|atp|wta)\b""", RegexOption.IGNORE_CASE),
        "Golf" to Regex("""\b(golf|pga|lpga)\b""", RegexOption.IGNORE_CASE),
        "Volleyball" to Regex("""\b(volleyball)\b""", RegexOption.IGNORE_CASE),
        // Soccer is only MLS.
        "MLS" to Regex("""\b(mls|major league soccer|leagues cup)\b""", RegexOption.IGNORE_CASE),
    )

    /** Sports that aren't on the Sports Hub list: events for these are left out. */
    private val notOnList = Regex(
        """\b(soccer|fútbol|futbol|uefa|premier league|epl|la ?liga|serie a|bundesliga|ligue 1|eredivisie|copa|champions league|europa|fa cup|carabao|spfl|liga mx|cricket|ipl|t20|odi|rugby|afl|darts|snooker|billiards|motogp|moto ?gp|wec|superbike|handball|badminton|table tennis|kabaddi|cycling|esports|horse racing)\b""",
        RegexOption.IGNORE_CASE,
    )

    /** Sport for a live event, null when it's a sport that isn't on the Sports Hub list. */
    internal fun sportOf(item: MetaPreview, catalogLabel: String = ""): String? {
        val text = (item.genres + item.name + catalogLabel).joinToString(" ")
        // American football / basketball words beat a bare "football" (soccer) list name.
        sportWords.firstOrNull { (_, regex) -> regex.containsMatchIn(text) }?.let { return it.first }
        if (notOnList.containsMatchIn(text) || Regex("""\bfootball\b""", RegexOption.IGNORE_CASE).containsMatchIn(text)) return null
        return "More Events"
    }

        private fun eventKey(title: String) = title.lowercase()
            .replace(Regex("""\b(live|hd|fhd|uhd|4k|8k|exclusive|stream|watch)\b"""), " ")
            .replace(Regex("[^a-z0-9]+"), "")
    }
}
