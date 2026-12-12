package com.nuvio.tv.core.search

import com.nuvio.tv.core.sync.KK_SEARCH_ROWS_KEY
import com.nuvio.tv.core.sync.LocalHomeCatalogSettingsState
import com.nuvio.tv.core.sync.SyncHomeCatalogPayload
import com.nuvio.tv.core.sync.SyncSearchRow
import com.nuvio.tv.core.sync.buildHomeCatalogSyncPayload
import com.nuvio.tv.core.sync.mergeHomeCatalogSettingsJson
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SearchRowSettingsTest {
    private data class Row(val key: String, val type: String)

    private val movies = Row("com.cinemeta:movie:top", "movie")
    private val series = Row("com.cinemeta:series:top", "series")
    private val music = Row("org.soundcloud:music:search", "music")
    private val podcasts = Row("org.pods:podcasts:search", "Podcasts")
    private val anime = Row("org.kitsu:anime:search", "anime")

    private fun order(items: List<Row>, prefs: List<SyncSearchRow>) =
        SearchRowSettings.apply(items, SearchRowSettings.toMap(prefs), { it.key }, { it.type }).map { it.key }

    @Test
    fun `music lists are off by default, the rest on in add-on order`() {
        assertEquals(
            listOf(movies.key, series.key, anime.key),
            order(listOf(movies, music, series, podcasts, anime), emptyList())
        )
    }

    @Test
    fun `saved order and switches win`() {
        val prefs = listOf(
            SyncSearchRow(music.key, enabled = true, order = 0),
            SyncSearchRow(series.key, enabled = true, order = 1),
            SyncSearchRow(movies.key, enabled = false, order = 2),
        )
        assertEquals(listOf(music.key, series.key), order(listOf(movies, series, music), prefs))
    }

    @Test
    fun `lists with no saved entry go last, in add-on order`() {
        val prefs = listOf(SyncSearchRow(series.key, enabled = true, order = 0))
        assertEquals(listOf(series.key, movies.key, anime.key), order(listOf(movies, anime, series), prefs))
    }

    @Test
    fun `key joins manifest id, type and catalog id`() {
        assertEquals("com.cinemeta:movie:top", SearchRowSettings.keyOf("com.cinemeta", "movie", "top"))
    }

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    @Test
    fun `a payload without kk_search_rows reads as null so local is kept`() {
        val decoded = json.decodeFromString(SyncHomeCatalogPayload.serializer(), """{"items":[]}""")
        assertNull(decoded.searchRows)
        val empty = json.decodeFromString(SyncHomeCatalogPayload.serializer(), """{"items":[],"kk_search_rows":[]}""")
        assertEquals(emptyList<SyncSearchRow>(), empty.searchRows)
    }

    @Test
    fun `a push without search rows keeps the remote ones`() {
        val remote = buildJsonObject {
            put(KK_SEARCH_ROWS_KEY, JsonArray(listOf(buildJsonObject { put("key", music.key); put("enabled", true); put("order", 0) })))
            put("hide_unreleased_content", false)
        }
        val local = json.encodeToJsonElement(SyncHomeCatalogPayload.serializer(), SyncHomeCatalogPayload(searchRows = null)).jsonObject
        assertEquals(JsonNull, local[KK_SEARCH_ROWS_KEY])
        val merged = mergeHomeCatalogSettingsJson(remote, local)
        assertEquals(music.key, merged[KK_SEARCH_ROWS_KEY]!!.jsonArray[0].jsonObject["key"]!!.jsonPrimitive.content)
    }

    @Test
    fun `a push carries the stored search rows`() {
        val stored = listOf(SyncSearchRow(series.key, enabled = false, order = 0))
        val payload = buildHomeCatalogSyncPayload(emptyList(), emptyList(), LocalHomeCatalogSettingsState(searchRows = stored))
        assertEquals(stored, payload.searchRows)
        val remote = buildJsonObject { put(KK_SEARCH_ROWS_KEY, JsonArray(emptyList())) }
        val merged = mergeHomeCatalogSettingsJson(remote, json.encodeToJsonElement(SyncHomeCatalogPayload.serializer(), payload).jsonObject)
        assertEquals(series.key, merged[KK_SEARCH_ROWS_KEY]!!.jsonArray[0].jsonObject["key"]!!.jsonPrimitive.content)
    }
}
