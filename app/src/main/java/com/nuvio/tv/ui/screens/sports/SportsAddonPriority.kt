package com.nuvio.tv.ui.screens.sports

/**
 * Premium sports add-ons are listed first everywhere sports links are shown:
 * Sports Streams always first, then Flix-Streams, StremVerse and Nebula Sports,
 * then every other add-on in its usual order.
 */
internal object SportsAddonPriority {
    /** Left out of the Sports Hub for now (owner's choice): Plavio Live. Still usable elsewhere in the app. */
    private val hubHidden = Regex("plavio", RegexOption.IGNORE_CASE)

    fun hiddenFromHub(addon: com.nuvio.tv.domain.model.Addon): Boolean =
        hubHidden.containsMatchIn(listOf(addon.id, addon.name, addon.displayName, addon.baseUrl).joinToString(" "))

    fun rank(vararg names: String?): Int {
        val identity = names.filterNotNull().joinToString(" ").lowercase().filter(Char::isLetterOrDigit)
        return when {
            "sportsstreams" in identity || "sportsfly" in identity -> 0
            "flixstream" in identity -> 1
            "stremverse" in identity -> 2
            "nebula" in identity -> 3
            else -> 4
        }
    }

    fun <T> sorted(items: List<T>, name: (T) -> String?): List<T> = items.sortedBy { rank(name(it)) }
}
