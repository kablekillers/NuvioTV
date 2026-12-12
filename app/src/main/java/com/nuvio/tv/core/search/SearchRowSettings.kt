package com.nuvio.tv.core.search

import com.nuvio.tv.core.sync.SyncSearchRow

/**
 * Search rows, set from Kable Killers Mobile (Settings > Homescreen > Search rows) and synced in
 * the home-catalog settings ("kk_search_rows"): which add-on search lists Search shows, and in
 * what order. Same rules as Mobile:
 * - key: add-on manifest id, catalog type and catalog id joined with ":".
 * - a list with no saved entry is on, except music lists, which are off.
 * - saved lists come in their saved order; lists with no entry follow, in add-on order.
 */
object SearchRowSettings {
    private val musicCatalogTypes = setOf(
        "music", "audio", "song", "songs", "album", "albums", "artist", "artists", "podcast", "podcasts", "radio"
    )

    fun isMusicType(type: String): Boolean = type.trim().lowercase() in musicCatalogTypes

    fun keyOf(manifestId: String, type: String, catalogId: String): String = "$manifestId:$type:$catalogId"

    /**
     * [items] in add-on order (each with its key and type), filtered to the switched-on lists and
     * sorted the way Search shows them.
     */
    fun <T> apply(
        items: List<T>,
        prefs: Map<String, SyncSearchRow>,
        keyOf: (T) -> String,
        typeOf: (T) -> String,
    ): List<T> = items.withIndex()
        .filter { (_, item) -> prefs[keyOf(item)]?.enabled ?: !isMusicType(typeOf(item)) }
        .sortedBy { (index, item) -> prefs[keyOf(item)]?.order ?: (100_000 + index) }
        .map { it.value }

    fun toMap(rows: List<SyncSearchRow>?): Map<String, SyncSearchRow> = rows.orEmpty().associateBy { it.key }
}
