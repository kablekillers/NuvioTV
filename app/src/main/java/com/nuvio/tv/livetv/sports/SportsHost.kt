package com.nuvio.tv.livetv.sports

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.navigation.NavController
import com.nuvio.tv.livetv.ui.LiveText
import com.nuvio.tv.ui.navigation.Screen
import com.nuvio.tv.ui.theme.NuvioTheme
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.delay

@EntryPoint
@InstallIn(SingletonComponent::class)
interface SportsEntryPoint {
    fun sportsRepository(): SportsRepository
    fun sportsPlayback(): com.nuvio.tv.livetv.player.LiveTvPlaybackController
}

/** Opens Live TV full screen on whatever it's now playing (or about to replay). */
fun openLiveTvFullscreen(navController: NavController) {
    // The shared video view starts full screen on its first frame. Going through the player
    // alias as well would open this destination twice and briefly expose the guide.
    com.nuvio.tv.livetv.ui.LiveTvFullscreen.request()
    navController.navigate(Screen.LiveTv.route) {
        popUpTo(navController.graph.startDestinationId) { saveState = true }
        launchSingleTop = true
        // A saved Live TV stack may end in Multiview; start only the single-player destination.
        // Sports is still saved above and restored by the return callback.
        restoreState = false
    }
}

/**
 * The score on Live TV's info bar, when the channel is showing a game we're sure about:
 * "CHI 24 – 17 DET · 3rd · 4:12". Nothing when Sports is off or scores are hidden.
 */
@Composable
fun SportsScoreTag(channelKey: String?) {
    if (channelKey == null) return
    val context = LocalContext.current
    val repo = remember {
        runCatching { EntryPointAccessors.fromApplication(context.applicationContext, SportsEntryPoint::class.java).sportsRepository() }.getOrNull()
    } ?: return
    val settings by repo.settings.collectAsState()
    val scores by SportsLive.byChannel.collectAsState()
    if (!settings.showInSidebar || !settings.scoreOnInfoBar || settings.hideScores) return
    val ev = scores[channelKey] ?: return
    val league = SportsCatalog.league(ev.leagueId) ?: return
    val sides = ev.ordered(league.sport)
    if (sides.size != 2) return
    Spacer(Modifier.width(6.dp))
    Row(
        Modifier.clip(RoundedCornerShape(6.dp)).background(SportsLook.Card).border(1.dp, Color.White.copy(alpha = 0.14f), RoundedCornerShape(6.dp)),
        verticalAlignment = Alignment.CenterVertically
    ) {
        sides.forEachIndexed { i, s ->
            Row(
                Modifier.background(bandColor(teamColor(s.team))).padding(horizontal = 6.dp, vertical = 1.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                LiveText(s.team.abbr.ifBlank { s.team.name }, color = Color.White, size = 10.sp, weight = FontWeight.Black)
                Spacer(Modifier.width(4.dp))
                ScoreLabel(s.score.orEmpty(), dim = false, size = 11.sp)
            }
            if (i == 0) Box(Modifier.width(1.dp).height(14.dp).background(SportsLook.Divider))
        }
        ev.status?.let { LiveText(it, color = Color.White, size = 10.sp, weight = FontWeight.Bold, modifier = Modifier.padding(horizontal = 6.dp)) }
    }
}

/**
 * The game card in the top right corner while the full info panel is up (OK while watching):
 * the same look as the Sports page's cards (each team on its band with the score, the status on
 * the right). Nothing when the channel isn't showing a game we're sure about. The corner clock
 * is hidden while the panel is up (the panel shows the time), so the two never overlap.
 */
@Composable
fun SportsCornerCard(channelKey: String?, use24h: Boolean, modifier: Modifier = Modifier) {
    if (channelKey == null) return
    val context = LocalContext.current
    val repo = remember {
        runCatching { EntryPointAccessors.fromApplication(context.applicationContext, SportsEntryPoint::class.java).sportsRepository() }.getOrNull()
    } ?: return
    val settings by repo.settings.collectAsState()
    val cards by SportsLive.cardByChannel.collectAsState()
    if (!settings.showInSidebar || !settings.scoreOnInfoBar) return
    val ev = cards[channelKey] ?: return
    val league = SportsCatalog.league(ev.leagueId) ?: return
    val sides = ev.ordered(league.sport)
    val now = System.currentTimeMillis()
    Row(
        modifier
            .width(330.dp)
            .height(if (sides.size == 2) 80.dp else 64.dp)
            .sportsFrame(focused = false, accent = NuvioTheme.colors.Secondary)
    ) {
        Column(Modifier.weight(1f).fillMaxHeight()) {
            if (sides.size == 2) {
                val showScore = ev.hasScore && !settings.hideScores
                val lead = if (showScore) sides.maxByOrNull { it.score?.toDoubleOrNull() ?: 0.0 } else null
                val tied = showScore && sides[0].score == sides[1].score
                sides.forEach { s ->
                    TeamBand(s, showScore, showScore && !tied && s != lead, followed = false, modifier = Modifier.weight(1f), logo = 26.dp, name = 12.sp, score = 19.sp)
                }
            } else {
                EventBand(ev, league, league.sport, Modifier.fillMaxSize())
            }
        }
        StatusColumn(ev, playing = false, now = now, use24h = use24h, hideScores = settings.hideScores, modifier = Modifier.width(112.dp))
    }
}

/**
 * The live game on [channelKey] (the same one the info bar's score uses), or null: Sports
 * off, the channel isn't showing a game we know of, or no channel.
 */
@Composable
fun rememberLiveGameOn(channelKey: String?): SportsEvent? {
    if (channelKey == null) return null
    val context = LocalContext.current
    val repo = remember {
        runCatching { EntryPointAccessors.fromApplication(context.applicationContext, SportsEntryPoint::class.java).sportsRepository() }.getOrNull()
    } ?: return null
    val settings by repo.settings.collectAsState()
    val cards by SportsLive.cardByChannel.collectAsState()
    if (!settings.showInSidebar) return null
    val ev = cards[channelKey] ?: return null
    return ev.takeIf { it.away != null && it.home != null }
}

/**
 * A game as a poster, for the guide's poster space: the two teams on flat halves of their colours,
 * the score written straight on the colours (no box behind it, like the Calendar's game cards),
 * the team behind dimmed, and a LIVE tag with the clock under it. Sized to whatever poster box
 * it's in (the small info panel's too).
 */
@Composable
fun SportsPosterCard(ev: SportsEvent, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val repo = remember {
        runCatching { EntryPointAccessors.fromApplication(context.applicationContext, SportsEntryPoint::class.java).sportsRepository() }.getOrNull()
    }
    val hideScores = repo?.settings?.collectAsState()?.value?.hideScores ?: false
    val league = SportsCatalog.league(ev.leagueId)
    val sides = if (league != null) ev.ordered(league.sport) else listOfNotNull(ev.away, ev.home)
    if (sides.size != 2) return
    val top = bandColor(teamColor(sides[0].team))
    val bottom = bandColor(teamColor(sides[1].team))
    androidx.compose.foundation.layout.BoxWithConstraints(modifier.background(SportsLook.Ink)) {
        val h = maxHeight
        val logo = h * 0.25f
        val tiny = h < 100.dp
        Column(Modifier.fillMaxSize()) {
            androidx.compose.foundation.layout.Box(Modifier.weight(1f).fillMaxWidth().background(top))
            androidx.compose.foundation.layout.Box(Modifier.weight(1f).fillMaxWidth().background(bottom))
        }
        Column(
            Modifier.fillMaxSize().padding(vertical = if (tiny) 4.dp else 8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.SpaceEvenly
        ) {
            TeamLogo(sides[0].team, logo)
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                val showScore = !hideScores && ev.hasScore
                if (showScore) {
                    val a = sides[0].score.orEmpty()
                    val b = sides[1].score.orEmpty()
                    val da = a.toDoubleOrNull()
                    val db = b.toDoubleOrNull()
                    // The team behind is dimmed, as on the Sports cards; a tie stays bright.
                    val dimA = da != null && db != null && da < db
                    val dimB = da != null && db != null && db < da
                    // A long score (112 – 124) steps down instead of running off the poster.
                    val size = (h.value * (if (a.length + b.length >= 6) 0.10f else 0.12f)).sp
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        LiveText(a, color = Color.White.copy(alpha = if (dimA) 0.6f else 1f), size = size, weight = FontWeight.Black, shadow = true)
                        LiveText(" – ", color = Color.White, size = size, weight = FontWeight.Black, shadow = true)
                        LiveText(b, color = Color.White.copy(alpha = if (dimB) 0.6f else 1f), size = size, weight = FontWeight.Black, shadow = true)
                    }
                } else {
                    LiveText("vs", color = Color.White, size = (h.value * 0.10f).sp, weight = FontWeight.Black, maxLines = 1, shadow = true)
                }
                if (!tiny) {
                    val status = ev.status?.takeIf { it.isNotBlank() }
                    val live = ev.state == GameState.LIVE
                    if (live || status != null) {
                        Spacer(Modifier.height(2.dp))
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            if (live) {
                                com.nuvio.tv.livetv.ui.LiveTag("● LIVE", SportsLook.Live, Color.White)
                                if (status != null) Spacer(Modifier.width(6.dp))
                            }
                            status?.let {
                                LiveText(it, color = Color.White, size = (h.value * 0.055f).coerceAtLeast(9f).sp, weight = FontWeight.Bold, maxLines = 1, shadow = true)
                            }
                        }
                    }
                }
            }
            TeamLogo(sides[1].team, logo)
        }
    }
}

