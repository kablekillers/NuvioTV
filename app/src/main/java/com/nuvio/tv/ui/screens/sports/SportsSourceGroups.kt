package com.nuvio.tv.ui.screens.sports

private val regionalFlag = Regex("""[\x{1F1E6}-\x{1F1FF}]{2}""")
private val foreignTag = Regex(
    """\((canada|ca|mx|mexico|uk|es|espa[nñ]ol|latino?|fr|de|br|ar|pt)\)|\bcanada\b|\blatino?\b""",
    RegexOption.IGNORE_CASE,
)
private const val US_FLAG = "🇺🇸"

/** A non-US feed ("(Canada)", "(MX)", "Latino", or a country flag other than 🇺🇸): kept off game pages. */
internal fun isForeignFeed(name: String): Boolean {
    if (foreignTag.containsMatchIn(name)) return true
    return regionalFlag.findAll(name).any { it.value != US_FLAG }
}

private val feedNoise = Regex(
    """\b(us|usa|sd|hd|fhd|uhd|4k|1080p?|720p?|geo.?blocked|live|backup|alt|ch\s*\d+|feed\s*\d*)\b|[^a-z0-9 ]""",
    RegexOption.IGNORE_CASE,
)
private val callSign = Regex("""\b[KW][A-Z]{2,3}\b""")
private val localAffiliate = Regex(
    """\b(cbs|fox|nbc|abc|cw)\b.*\(?\b[KW][A-Z]{2,3}\b\)?|\(?\b[KW][A-Z]{2,3}\b\)?.*\b(cbs|fox|nbc|abc|cw)\b""",
    RegexOption.IGNORE_CASE,
)
private val networkWord = Regex("""\b(cbs|fox|nbc|abc|cw)\b""", RegexOption.IGNORE_CASE)

/**
 * One key for every version of a channel: "NFL Red Zone", "NFL RedZone" and "US| NFL REDZONE [BK]" all
 * become "nflredzone". Local CBS/FOX/NBC/ABC/CW stations with a call sign (WAFB, KPIX…) become one
 * "cbs local stations" card.
 */
internal fun channelKey(name: String): String {
    val noFlags = name.replace(regionalFlag, " ")
    if (localAffiliate.containsMatchIn(noFlags) && callSign.containsMatchIn(name)) {
        networkWord.find(name)?.let { return it.value.lowercase() + " local stations" }
    }
    return noFlags.replace(Regex("""\[[^\]]*\]|\([^)]*\)"""), " ").lowercase()
        .replace(feedNoise, " ").replace(Regex("""\s+"""), "")
}

/** One card: a single link, an add-on's game feeds combined, or one channel across add-ons. */
internal data class SourceGroup(val key: String, val title: String, val members: List<SportsCatalogMatch>) {
    val isGameFeeds: Boolean get() = key.endsWith("|game")

    /** The link a tap plays: a ⚡ Working one when there is one. */
    val lead: SportsCatalogMatch get() = members.firstOrNull { SportsLinkVerifier.isWorking(it) } ?: members.first()
}

/**
 * Combines links into cards for a game page: each add-on's game feeds (title names both teams) into
 * one card, and each channel into one card across all add-ons. Order follows each card's first link.
 */
internal fun groupSources(list: List<SportsCatalogMatch>): List<SourceGroup> {
    val groups = LinkedHashMap<String, MutableList<SportsCatalogMatch>>()
    list.forEach { source ->
        val key = if (source.score >= 50) source.addon.baseUrl + "|game" else "ch|" + channelKey(source.title)
        groups.getOrPut(key) { mutableListOf() } += source
    }
    return groups.map { (key, members) ->
        val title = when {
            key.endsWith("|game") && members.size > 1 ->
                "${members.first().addon.displayName} · ${members.size} game feeds combined"
            key.endsWith(" local stations") -> key.removePrefix("ch|").substringBefore(' ').uppercase() + " local stations"
            else -> members.first().title
        }
        SourceGroup(key, title, members)
    }
}
