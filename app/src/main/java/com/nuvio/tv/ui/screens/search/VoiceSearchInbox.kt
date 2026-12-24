package com.nuvio.tv.ui.screens.search

import kotlinx.coroutines.flow.MutableStateFlow

/**
 * Words spoken into the remote's microphone button, delivered by the TV as a search for the app
 * on screen. Music search takes them while it's showing; otherwise the movie and TV search does.
 */
object VoiceSearchInbox {
    /** A spoken search waiting to be shown. Blank means "open search" with no words yet. */
    val pending = MutableStateFlow<String?>(null)

    /** True while the Music search box is on screen. */
    @Volatile var musicSearchShowing: Boolean = false

    fun post(query: String) { pending.value = query.trim() }

    /** Takes the waiting search, once. */
    fun take(): String? = pending.getAndSetCompat()

    private fun MutableStateFlow<String?>.getAndSetCompat(): String? {
        while (true) {
            val current = value ?: return null
            if (compareAndSet(current, null)) return current
        }
    }
}
