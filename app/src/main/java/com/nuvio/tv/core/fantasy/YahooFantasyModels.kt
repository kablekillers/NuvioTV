package com.nuvio.tv.core.fantasy

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** The Sports Hub's Yahoo Fantasy summary, as the Kable Killers backup Worker sends it. */
@Serializable
data class YahooFantasySummary(
    val connected: Boolean = false,
    val reason: String? = null,
    val teams: List<YahooTeamChoice> = emptyList(),
    val league: YahooLeague? = null,
    @SerialName("my_team") val myTeam: YahooTeamChoice? = null,
    val matchup: YahooMatchup? = null,
    val roster: List<YahooPlayer> = emptyList(),
    val standings: List<YahooStanding> = emptyList(),
)

@Serializable
data class YahooTeamChoice(
    @SerialName("team_key") val teamKey: String,
    val name: String? = null,
    @SerialName("league_name") val leagueName: String? = null,
    val logo: String? = null,
)

@Serializable
data class YahooLeague(val name: String? = null, val week: Int? = null, val season: Int? = null)

@Serializable
data class YahooMatchup(
    val week: Int? = null,
    val status: String? = null,
    @SerialName("is_playoffs") val isPlayoffs: Boolean = false,
    val me: YahooSide? = null,
    val opponent: YahooSide? = null,
)

@Serializable
data class YahooSide(
    @SerialName("team_key") val teamKey: String? = null,
    val name: String? = null,
    val logo: String? = null,
    val points: Double? = null,
    val projected: Double? = null,
    @SerialName("win_probability") val winProbability: Double? = null,
)

@Serializable
data class YahooPlayer(
    val name: String,
    val slot: String? = null,
    val position: String? = null,
    val team: String? = null,
    val status: String? = null,
    val injury: String? = null,
    val bye: Int? = null,
    val points: Double? = null,
    val projected: Double? = null,
    val headshot: String? = null,
)

@Serializable
data class YahooStanding(
    @SerialName("team_key") val teamKey: String? = null,
    val name: String? = null,
    val logo: String? = null,
    val rank: Int? = null,
    val wins: Int = 0,
    val losses: Int = 0,
    val ties: Int = 0,
    @SerialName("points_for") val pointsFor: Double? = null,
    val mine: Boolean = false,
)

data class YahooConnectStart(val state: String, val url: String, val expiresInSeconds: Int)
