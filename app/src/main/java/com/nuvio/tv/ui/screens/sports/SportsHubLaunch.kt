package com.nuvio.tv.ui.screens.sports

/**
 * Opens a game's page in the Sports Hub (with your sports add-ons' links) from somewhere else in
 * the app: Live TV's Sports page. Live TV's games carry ESPN ids ("espn:football/nfl:401772001");
 * the Sports Hub knows the same games under its own league names.
 */
object SportsHubLaunch {
    data class Request(val league: SportsLeague, val espnId: String)

    /** Set by the app's navigation: shows the Sports Hub. */
    @Volatile
    var navigate: (() -> Unit)? = null

    @Volatile
    private var pending: Request? = null

    private fun requestFor(liveTvEventId: String): Request? {
        if (!liveTvEventId.startsWith("espn:")) return null
        val path = liveTvEventId.removePrefix("espn:").substringBeforeLast(':')
        val espnId = liveTvEventId.substringAfterLast(':')
        if (espnId.isBlank()) return null
        val league = SportsLeague.entries.firstOrNull { it.scoreboardPath == path } ?: return null
        return Request(league, espnId)
    }

    /** True when the Sports Hub has this Live TV game's league. */
    fun canOpen(liveTvEventId: String): Boolean = navigate != null && requestFor(liveTvEventId) != null

    fun open(liveTvEventId: String) {
        val request = requestFor(liveTvEventId) ?: return
        pending = request
        navigate?.invoke()
    }

    /** The game the Sports Hub should open, once. */
    fun take(): Request? = pending.also { pending = null }
}
