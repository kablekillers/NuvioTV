package com.nuvio.tv.ui.screens.sports

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.compose.AsyncImage
import com.nuvio.tv.core.backup.KableKillersBackupService
import com.nuvio.tv.core.fantasy.YahooFantasySummary
import com.nuvio.tv.core.fantasy.YahooPlayer
import com.nuvio.tv.core.fantasy.YahooSide
import com.nuvio.tv.core.qr.QrCodeGenerator
import com.nuvio.tv.ui.theme.CinemaGold
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.Locale
import javax.inject.Inject

/** What the Fantasy tab shows. */
sealed interface FantasyState {
    data object Loading : FantasyState
    data class NotConnected(val reason: String? = null) : FantasyState
    data class Connecting(val qr: Bitmap?, val url: String, val message: String? = null) : FantasyState
    data class Connected(val summary: YahooFantasySummary, val refreshing: Boolean = false, val error: String? = null) : FantasyState
    data class Failed(val message: String) : FantasyState
}

/**
 * Yahoo Fantasy in the Sports Hub. Signing in happens on the phone (QR code); the Kable Killers
 * backup keeps the Yahoo sign-in, so this TV only asks for a summary: refreshed every 2 minutes
 * while the tab is open (Yahoo updates points live on game days).
 */
@HiltViewModel
class SportsFantasyViewModel @Inject constructor(
    private val backup: KableKillersBackupService,
) : ViewModel() {
    private val _state = MutableStateFlow<FantasyState>(FantasyState.Loading)
    val state: StateFlow<FantasyState> = _state.asStateFlow()
    private var teamKey: String? = null
    private var connectJob: Job? = null

    fun refresh(quiet: Boolean = false) {
        viewModelScope.launch {
            val current = _state.value
            if (current is FantasyState.Connecting) return@launch
            if (current is FantasyState.Connected) _state.value = current.copy(refreshing = true)
            else if (!quiet) _state.value = FantasyState.Loading
            backup.yahooSummary(teamKey).fold(
                onSuccess = { summary ->
                    _state.value = when {
                        !summary.connected -> FantasyState.NotConnected(summary.reason)
                        summary.myTeam == null -> FantasyState.NotConnected(summary.reason ?: "No fantasy football team on this Yahoo account this season.")
                        else -> FantasyState.Connected(summary)
                    }
                },
                onFailure = { error ->
                    val now = _state.value
                    _state.value = if (now is FantasyState.Connected) now.copy(refreshing = false, error = error.message)
                    else FantasyState.Failed(error.message ?: "Yahoo Fantasy didn't load.")
                }
            )
        }
    }

    fun selectTeam(key: String) {
        teamKey = key
        refresh()
    }

    fun connect() {
        connectJob?.cancel()
        connectJob = viewModelScope.launch {
            val start = backup.yahooStart().getOrElse {
                _state.value = FantasyState.Failed(it.message ?: "Couldn't start the Yahoo sign-in.")
                return@launch
            }
            val qr = runCatching { QrCodeGenerator.generate(start.url, 420, margin = 1) }.getOrNull()
            _state.value = FantasyState.Connecting(qr, start.url)
            val deadline = System.currentTimeMillis() + start.expiresInSeconds * 1000L
            while (isActive && System.currentTimeMillis() < deadline) {
                delay(3_000)
                val status = backup.yahooPoll(start.state).getOrNull() ?: continue
                when {
                    status == "connected" -> { _state.value = FantasyState.Loading; refresh(); return@launch }
                    status == "expired" -> break
                    status.startsWith("failed") -> {
                        _state.value = FantasyState.Connecting(qr, start.url, "Yahoo didn't connect: ${status.removePrefix("failed: ")}. Scan again to retry.")
                    }
                }
            }
            _state.value = FantasyState.NotConnected("The sign-in code expired. Pick Connect Yahoo for a new one.")
        }
    }

    fun cancelConnect() {
        connectJob?.cancel()
        _state.value = FantasyState.NotConnected()
    }

    fun disconnect() {
        viewModelScope.launch {
            backup.yahooDisconnect()
            teamKey = null
            _state.value = FantasyState.NotConnected()
        }
    }
}

private val FCard = Color.White.copy(alpha = 0.045f)
private val FBorder = Color.White.copy(alpha = 0.07f)
private val FMuted = Color(0xFF9E998F)
private val FSoft = Color(0xFFCFC9BE)
private val FWin = Color(0xFF5FD38D)
private val FLose = Color(0xFFFF7B86)

private fun pts(value: Double?): String = value?.let { String.format(Locale.US, "%.2f", it) } ?: "–"

@Composable
internal fun FantasyPanel(viewModel: SportsFantasyViewModel = hiltViewModel()) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    // Refresh when the tab opens, then every 2 minutes while it's showing.
    LaunchedEffect(Unit) {
        viewModel.refresh()
        while (true) {
            delay(120_000)
            if (viewModel.state.value is FantasyState.Connected) viewModel.refresh(quiet = true)
        }
    }
    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        when (val s = state) {
            FantasyState.Loading -> FantasyInfo("Loading your Yahoo Fantasy league…")
            is FantasyState.Failed -> {
                FantasyInfo(s.message)
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    FantasyButton("Try again") { viewModel.refresh() }
                    FantasyButton("Connect Yahoo") { viewModel.connect() }
                }
            }
            is FantasyState.NotConnected -> {
                FantasyInfo(
                    (s.reason?.let { "$it\n\n" } ?: "") +
                        "Connect your Yahoo Fantasy Football team to see this week's matchup, your roster's points and the league standings here."
                )
                FantasyButton("Connect Yahoo") { viewModel.connect() }
            }
            is FantasyState.Connecting -> ConnectingCard(s) { viewModel.cancelConnect() }
            is FantasyState.Connected -> ConnectedContent(s, viewModel)
        }
    }
}

@Composable
private fun FantasyInfo(message: String) {
    Text(
        message,
        color = FSoft,
        modifier = Modifier.fillMaxWidth()
            .background(FCard, RoundedCornerShape(16.dp))
            .border(1.dp, FBorder, RoundedCornerShape(16.dp))
            .padding(18.dp)
    )
}

@Composable
private fun FantasyButton(label: String, onClick: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(50)
    Text(
        label,
        color = if (focused) Color(0xFF111111) else CinemaGold.Soft,
        fontWeight = FontWeight.Bold,
        fontSize = 15.sp,
        modifier = Modifier
            .clip(shape)
            .background(if (focused) CinemaGold.Base else FCard, shape)
            .border(if (focused) 3.dp else 1.dp, if (focused) CinemaGold.Soft else CinemaGold.Base.copy(alpha = 0.5f), shape)
            .onFocusChanged { focused = it.isFocused }
            .clickable(onClick = onClick)
            .padding(horizontal = 22.dp, vertical = 10.dp)
    )
}

@Composable
private fun ConnectingCard(s: FantasyState.Connecting, onCancel: () -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth()
            .background(FCard, RoundedCornerShape(16.dp))
            .border(1.dp, FBorder, RoundedCornerShape(16.dp))
            .padding(22.dp),
        horizontalArrangement = Arrangement.spacedBy(26.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(Modifier.size(220.dp).clip(RoundedCornerShape(12.dp)).background(Color.White), contentAlignment = Alignment.Center) {
            if (s.qr != null) Image(s.qr.asImageBitmap(), contentDescription = "Yahoo sign-in QR code", modifier = Modifier.size(208.dp))
        }
        Column(verticalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.weight(1f)) {
            Text("Connect Yahoo Fantasy", color = Color.White, fontSize = 22.sp, fontWeight = FontWeight.ExtraBold)
            Text("1. Scan the code with your phone's camera.", color = FSoft, fontSize = 16.sp)
            Text("2. Sign in to Yahoo and tap Agree.", color = FSoft, fontSize = 16.sp)
            Text("3. Your team shows up here by itself.", color = FSoft, fontSize = 16.sp)
            s.message?.let { Text(it, color = FLose, fontSize = 15.sp) }
            Text("Waiting for your phone… (the code works for 15 minutes)", color = FMuted, fontSize = 14.sp)
            Spacer(Modifier.size(4.dp))
            FantasyButton("Cancel", onCancel)
        }
    }
}

@Composable
private fun ConnectedContent(s: FantasyState.Connected, viewModel: SportsFantasyViewModel) {
    val summary = s.summary
    val league = summary.league
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(
            listOfNotNull(league?.name, league?.week?.let { "Week $it" }, summary.matchup?.takeIf { it.isPlayoffs }?.let { "Playoffs" })
                .joinToString(" · "),
            color = CinemaGold.Soft, fontSize = 18.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f)
        )
        if (s.refreshing) Text("Updating…", color = FMuted, fontSize = 13.sp)
        FantasyButton("Refresh") { viewModel.refresh() }
        if (summary.teams.size > 1) {
            val next = summary.teams.getOrNull((summary.teams.indexOfFirst { it.teamKey == summary.myTeam?.teamKey } + 1) % summary.teams.size)
            next?.let { team -> FantasyButton("Switch team") { viewModel.selectTeam(team.teamKey) } }
        }
        FantasyButton("Disconnect") { viewModel.disconnect() }
    }
    s.error?.let { Text("Couldn't update: $it", color = FLose, fontSize = 13.sp) }

    summary.matchup?.let { m ->
        Row(
            modifier = Modifier.fillMaxWidth()
                .background(FCard, RoundedCornerShape(18.dp))
                .border(1.dp, FBorder, RoundedCornerShape(18.dp))
                .padding(horizontal = 24.dp, vertical = 18.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            MatchupSide(m.me, alignEnd = false, ahead = (m.me?.points ?: 0.0) >= (m.opponent?.points ?: 0.0), modifier = Modifier.weight(1f))
            Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.padding(horizontal = 16.dp)) {
                Text("VS", color = FMuted, fontWeight = FontWeight.ExtraBold)
                Text(
                    when (m.status) { "postevent" -> "Final"; "midevent" -> "Live"; "preevent" -> "Upcoming"; else -> m.status.orEmpty() },
                    color = if (m.status == "midevent") FLose else FMuted, fontSize = 12.sp
                )
            }
            MatchupSide(m.opponent, alignEnd = true, ahead = (m.opponent?.points ?: 0.0) > (m.me?.points ?: 0.0), modifier = Modifier.weight(1f))
        }
    }

    Row(horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.Top) {
        Column(
            modifier = Modifier.weight(1.4f)
                .background(FCard, RoundedCornerShape(16.dp))
                .border(1.dp, FBorder, RoundedCornerShape(16.dp))
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Text("MY ROSTER · ${summary.myTeam?.name.orEmpty()}", color = CinemaGold.Soft, fontWeight = FontWeight.Bold, fontSize = 14.sp)
            if (summary.roster.isEmpty()) Text("No players yet.", color = FMuted)
            val (starters, bench) = summary.roster.partition { it.slot != "BN" && it.slot != "IR" && it.slot != "IR+" }
            val week = league?.week
            starters.forEach { RosterRow(it, week) }
            if (bench.isNotEmpty()) {
                Text("BENCH", color = FMuted, fontSize = 12.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 6.dp))
                bench.forEach { RosterRow(it, week) }
            }
        }
        Column(
            modifier = Modifier.weight(1f)
                .background(FCard, RoundedCornerShape(16.dp))
                .border(1.dp, FBorder, RoundedCornerShape(16.dp))
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Text("STANDINGS", color = CinemaGold.Soft, fontWeight = FontWeight.Bold, fontSize = 14.sp)
            summary.standings.forEach { row ->
                Row(
                    modifier = Modifier.fillMaxWidth()
                        .background(if (row.mine) CinemaGold.Base.copy(alpha = 0.14f) else Color.Transparent, RoundedCornerShape(8.dp))
                        .padding(horizontal = 8.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("${row.rank ?: "–"}", color = FMuted, fontSize = 14.sp, modifier = Modifier.width(26.dp))
                    Text(row.name.orEmpty(), color = if (row.mine) Color.White else FSoft, fontSize = 14.sp,
                        fontWeight = if (row.mine) FontWeight.Bold else FontWeight.Normal,
                        maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                    Text("${row.wins}-${row.losses}${if (row.ties > 0) "-${row.ties}" else ""}", color = FSoft, fontSize = 14.sp)
                }
            }
        }
    }
}

@Composable
private fun MatchupSide(side: YahooSide?, alignEnd: Boolean, ahead: Boolean, modifier: Modifier) {
    Row(
        modifier = modifier,
        horizontalArrangement = if (alignEnd) Arrangement.End else Arrangement.Start,
        verticalAlignment = Alignment.CenterVertically
    ) {
        val logo: @Composable () -> Unit = {
            AsyncImage(model = side?.logo, contentDescription = null, modifier = Modifier.size(64.dp).clip(CircleShape).background(Color(0xFF141317)))
        }
        if (!alignEnd) { logo(); Spacer(Modifier.width(14.dp)) }
        Column(horizontalAlignment = if (alignEnd) Alignment.End else Alignment.Start, modifier = Modifier.weight(1f, fill = false)) {
            Text(side?.name ?: "—", color = Color.White, fontSize = 17.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(pts(side?.points), color = if (ahead) FWin else Color.White, fontSize = 34.sp, fontWeight = FontWeight.ExtraBold)
            val extra = listOfNotNull(
                side?.projected?.let { "Proj ${pts(it)}" },
                side?.winProbability?.let { "${(it * 100).toInt()}% to win" }
            ).joinToString(" · ")
            if (extra.isNotEmpty()) Text(extra, color = FMuted, fontSize = 13.sp)
        }
        if (alignEnd) { Spacer(Modifier.width(14.dp)); logo() }
    }
}

@Composable
private fun RosterRow(p: YahooPlayer, week: Int?) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
        Text(p.slot ?: "–", color = FMuted, fontSize = 13.sp, fontWeight = FontWeight.Bold, modifier = Modifier.width(44.dp))
        Column(Modifier.weight(1f)) {
            Text(p.name, color = Color.White, fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            val info = listOfNotNull(
                listOfNotNull(p.team?.uppercase(), p.position).joinToString(" · ").ifBlank { null },
                p.status?.let { "⚠ $it" },
                p.bye?.takeIf { it == week }?.let { "On bye" },
            ).joinToString("  ")
            if (info.isNotEmpty()) Text(info, color = if (p.status != null) FLose else FMuted, fontSize = 12.sp)
        }
        Text(pts(p.points), color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.Bold)
    }
}
