package com.nuvio.tv.music

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * The listener's own lyric timing fix for a song (Lyrics sooner / later), saved on this phone per
 * song. Positive = lyrics show later.
 */
object MusicLyricsTiming {
    private const val PREFS = "kk_lyrics_timing"
    const val STEP_MS = 250L
    private var prefs: SharedPreferences? = null
    private val _offsets = MutableStateFlow<Map<String, Long>>(emptyMap())
    val offsets: StateFlow<Map<String, Long>> = _offsets.asStateFlow()

    @Synchronized
    fun init(context: Context) {
        if (prefs != null) return
        val store = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        prefs = store
        _offsets.value = store.all.mapNotNull { (k, v) -> (v as? Long)?.let { k to it } }.toMap()
    }

    fun offsetFor(videoId: String): Long = _offsets.value[videoId] ?: 0L

    fun nudge(videoId: String, byMs: Long) = set(videoId, offsetFor(videoId) + byMs)

    fun reset(videoId: String) = set(videoId, 0L)

    private fun set(videoId: String, value: Long) {
        if (videoId.isBlank()) return
        val clamped = value.coerceIn(-60_000L, 60_000L)
        _offsets.value = if (clamped == 0L) _offsets.value - videoId else _offsets.value + (videoId to clamped)
        prefs?.edit()?.apply { if (clamped == 0L) remove(videoId) else putLong(videoId, clamped) }?.apply()
    }
}
