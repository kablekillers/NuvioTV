@file:OptIn(ExperimentalTvMaterial3Api::class)

package com.nuvio.tv.ui.components

import android.content.Context
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.tv.material3.Border
import androidx.tv.material3.Card
import androidx.tv.material3.CardDefaults
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.Text
import com.nuvio.tv.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/**
 * "What's new" box for Kable Killers TV, shown once after the app is updated to a new version
 * (never on a fresh install). Notes for each version live here; when a version has none, its
 * GitHub release notes are used.
 */
internal object TvWhatsNewNotes {
    val byVersion: Map<String, List<String>> = mapOf(
        "1.1.45" to listOf(
            "Fixed movies and episodes going black a few seconds in (sound still playing) on TCL and onn TVs.",
            "Fewer closes after pressing Home during a video.",
        ),
        "1.1.44" to listOf(
            "Fixed episodes going black after a few seconds (sound still playing) on TCL and onn TVs, mostly when the next episode started.",
        ),
        "1.1.43" to listOf(
            "Home rows you hide or move on your phone now show up on the TV when you open the app again, on every profile.",
            "Fixed old Home rows coming back on Profile 2 and up.",
        ),
        "1.1.42" to listOf(
            "Kable Killers - For you is now two rows, Movies and TV Shows, with titles always shown on the cards.",
            "Fewer closes after pressing Home during a show: the player lets go while you're away and comes back paused at the same spot.",
        ),
        "1.1.41" to listOf(
            "Voice typing fixed in Search: select the search box, press OK for the keyboard, then press and hold the remote's mic and speak.",
        ),
        "1.1.40" to listOf(
            "Voice typing with the remote's microphone now works in Search: select the search box, hold the mic and speak.",
        ),
        "1.1.39" to listOf(
            "New Kable Killers - For you row under Continue Watching: picks just for this profile, learned from what it watches, saves and rates. Long-press a card for Loved, Liked or Not for me.",
            "See all on that row opens the Kable Killers page with movie and series picks, moods and genres.",
            "The remote's microphone button now types into the search box.",
        ),
        "1.1.38" to listOf(
            "Select anyone in a movie or show's Cast row to see every movie and show they've been in.",
            "Crash reports now say what the app was doing in the background, to track down the remaining closes on onn boxes.",
        ),
        "1.1.37" to listOf(
            "Voice typing with the remote's microphone now fills in the search box (hold the mic while you talk).",
            "Sync by ear works with the remote again: Heard is selected when it opens, and Left/Right move between Heard, Saw and Done.",
        ),
        "1.1.36" to listOf(
            "The remote's microphone button now works in the app: say a title and it opens search with your words (in Music search, it searches music).",
        ),
        "1.1.35" to listOf(
            "Fewer closes on onn 4K and Android 14 boxes: when Android starts the app in the background (launcher rows, boot), its startup work now waits until you open it.",
            "Leaving the app no longer gets it closed while the Continue Watching launcher row updates.",
            "On 2 GB boxes the app lets go of cached pictures when the TV runs low on memory, so it's less likely to be closed while you watch.",
        ),
        "1.1.34" to listOf(
            "Kable Killers picks: a Home row of titles chosen from what this profile watches, saves and rates. See all opens picks by mood and genre, plus your watch level.",
            "Rate any title Loved, Liked or Not for me (long-press a poster, or on its page). Each profile has its own picks.",
            "Music lyrics: more word-by-word lyrics, better timing when lyrics started early, and Sooner / Later buttons if a song is still off.",
        ),
        "1.1.33" to listOf(
            "Built-in VPN: a TV that was reset or reinstalled now keeps its own VPN connection instead of taking a new one.",
        ),
        "1.1.32" to listOf(
            "Fewer closes on onn 4K and Fire TV Sticks: trailer lookups, link tests and add-on retries now stop while the app is in the background.",
        ),
        "1.1.31" to listOf(
            "Fewer freezes and closes on onn 4K and Fire TV Sticks: the app uses less memory and goes quiet when you leave it.",
        ),
        "1.1.30" to listOf(
            "Voice typing in Search and Music search keeps every word you say (it only kept the first word).",
        ),
        "1.1.29" to listOf(
            "Fixed Music mixes (mood and genre mixes, artist mixes) saying \"This playlist couldn't be opened\" when signed in.",
        ),
        "1.1.28" to listOf(
            "Fixed Music doing nothing when you press play: if YouTube asks this TV to sign in, Music now uses your YouTube sign-in or asks you to sign in.",
            "Trailers and Music no longer get in each other's way.",
            "Search shows the same search rows, in the same order, that you set in Kable Killers Mobile (Settings > Homescreen > Search rows).",
        ),
        "1.1.27" to listOf(
            "\"Auto-play best tested link\" is back on for everyone. It now plays the top working link even when no link reaches the usual quality bar.",
            "Trailers play when you rest on a poster on Home, and find their trailer faster.",
            "Crash reports send themselves to Kable Killers the next time the app opens, so problems get fixed sooner.",
        ),
        "1.1.26" to listOf(
            "4K links no longer buffer on Fire Sticks and Onn sticks: on low-end devices auto-play starts the best 1080p link instead.",
            "New: Settings → Playback → Max auto-play quality (Auto, 1080p or 4K), set per device.",
            "4K links on low-end devices are marked \"may buffer\" so you know before picking one.",
        ),
        "1.1.25" to listOf(
            "Fixed the app staying on a black screen or showing no catalogs when it opens (especially on Onn sticks). Press any button to skip the intro.",
            "Catalogs that didn't load at startup now load by themselves once the internet is back.",
            "Episodes play the next one automatically with no \"Still watching?\" question.",
            "If a movie or episode link slows down while playing, the app switches to the next best tested link.",
        ),
        "1.1.24" to listOf(
            "Press Play and the app tests the links first, then starts the fastest working 1080p one. It never auto-plays an untested link (Settings → Playback → Auto-play best tested link).",
            "New option: Merge all sources (Settings → Playback) shows every add-on's links in one list, duplicates removed, cached and sharpest first.",
            "The next episode now counts down 10 seconds before it starts.",
            "Sports Hub and Live TV search Plavio TV again.",
        ),
        "1.1.23" to listOf(
            "Music: explicit versions are picked over clean ones (switch it off in Music settings → Prefer explicit versions).",
            "Music: artist pages start with their most popular songs.",
            "Music: fixed songs that wouldn't play and showed \"fromNullable result is null\".",
        ),
        "1.1.22" to listOf(
            "Fixed the app closing near the end of a movie or episode and again at the same spot when you went back in.",
        ),
        "1.1.21" to listOf(
            "Faster links: links start loading and testing while you're on a movie or episode page.",
            "Slow or broken add-ons no longer hold up the list; they're cut off sooner and listed last.",
            "Reopening a movie or episode plays the link that worked last time.",
            "Top links match your internet speed, so a 4K link that would buffer ranks below a smooth one.",
            "The next episode's links are ready before the current one ends.",
            "New Lite mode (Settings → Advanced → Performance) makes older Fire Sticks feel quicker.",
        ),
        "1.1.20" to listOf(
            "Movies and shows: links are tested before you pick. Working ones show ⚡ Working with their speed, and the best six are at the top.",
            "Music Party: scanning the QR code now opens the party page so guests can add songs.",
            "Updates show up without restarting the app.",
        ),
        "1.1.19" to listOf(
            "Sports Hub: links are tested before you pick. Up to six that play show under ⚡ Top Working, and the rest are combined into one card per add-on or channel.",
            "NFL Channels: one card for NFL RedZone and one for NFL Network, with every add-on's links inside.",
            "PenguPlay sports lists, plus cleaner matching (no empty slots, ESPN+ or foreign feeds on game pages).",
            "Live TV: hold OK on a channel in the guide to see its Sources. Each link shows its add-on and real picture quality, and the one you pick is kept for that channel.",
            "Live TV picks the sharpest working link from all sources, and a channel that drops reopens on another link by itself.",
        ),
        "1.1.18" to listOf(
            "Sports Hub: team logos on every game card, a search progress bar, and links that were tested and play marked ✓ Verified at the top.",
            "Faster sports links: the best-quality links are checked first, and the first one that works is used.",
            "Live TV: new Sports page (🏈 at the top of the guide) with scores and which channels show each game.",
            "Trailers from IMDb first, and trailer previews on cards.",
            "Subtitles while muted, and hold Down in the player to turn subtitles on or off.",
            "Install Apps shows every app from the Kable Killers store. New Kable Killers - For you row and Send a report in Settings › About.",
            "More work on Music closing the app on some Fire TV sticks.",
        ),
        "1.1.17" to listOf(
            "Fixed: the app closing a few seconds after opening on some TVs after the 1.1.16 update. Your Continue Watching stays put.",
        ),
        "1.1.16" to listOf(
            "Live TV: a fuller classic cable lineup (about 150 channels), with free links tried first and your add-ons as backup.",
            "Live TV guide fixed: each channel now shows its own listings.",
            "Fixed: Music closing the app on some Fire TV sticks.",
            "Trailers play again, and YouTube videos play in the app without asking you to sign in.",
            "New: built-in VPN in Settings › VPN, which you can turn on and off.",
            "Multi-View can be picked for every link in US Channels, and Music shows your YouTube Music account.",
            "New profiles get Live TV right away.",
        ),
        "1.1.15" to listOf(
            "Fixed: on some TVs the app closed right after picking a profile. Home now skips anything it can't load instead of closing.",
            "If the app ever closes unexpectedly, a crash report now shows the next time you open it. Scan its QR code with your phone and send it to Kable Killers.",
            "Crash report is also in Settings › About.",
        ),
        "1.1.14" to listOf(
            "Sports Hub is now American sports only, with an All tab plus a tab for each sport, game stats, season stats before games, and standings.",
            "Sports links show up as each add-on answers, links that worked for you before are listed first, and dead links are hidden.",
            "My Teams alerts: a small banner when your team's game is about to start, starts, is close late, or ends.",
            "Live TV: the classic cable lineup with a live TV guide, and it opens right away.",
            "Music: a new player, matching Kable Killers Mobile.",
            "Coming up: upcoming episodes of your shows, above Continue Watching.",
            "Hidden rows set on your phone now stay hidden on the TV, on every profile.",
            "Continue Watching stays private to each household, including Profile 1.",
            "Messages from Kable Killers now show on the TV too.",
        ),
        "1.1.13" to listOf(
            "Fixed: each profile has its own Continue Watching again. Profile 1 syncs to the cloud; other profiles stay on this TV.",
            "Fixed: the profile button is back at the top of the side menu. Press up from Home to switch profiles.",
            "A What's new box like this one now appears after each update.",
            "Music and YouTube tabs in the sidebar, under Sports Hub.",
            "Night mode in the audio panel: Off, Low, Medium or High.",
            "Sync by ear in the subtitle panel fixes out-of-sync subtitles.",
            "Preview pictures while fast-forwarding or rewinding, now faster because they're made in the background.",
        ),
    )
}

private object TvWhatsNewStorage {
    private const val PREFS = "kk_tv_whats_new"
    private const val KEY = "last_seen_version"

    fun lastSeen(context: Context): String? =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY, null)

    fun setLastSeen(context: Context, version: String) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY, version).apply()
    }

    fun wasUpdatedSinceInstall(context: Context): Boolean = runCatching {
        @Suppress("DEPRECATION")
        val info = context.packageManager.getPackageInfo(context.packageName, 0)
        info.lastUpdateTime > info.firstInstallTime + 60_000L
    }.getOrDefault(false)
}

private suspend fun releaseNotesFromGitHub(version: String): List<String> = withContext(Dispatchers.IO) {
    val connection = (URL("https://api.github.com/repos/kablekillers/NuvioTV/releases/tags/v$version").openConnection() as HttpURLConnection).apply {
        connectTimeout = 10_000
        readTimeout = 15_000
        setRequestProperty("Accept", "application/vnd.github+json")
    }
    try {
        if (connection.responseCode !in 200..299) return@withContext emptyList()
        val body = JSONObject(connection.inputStream.bufferedReader().use { it.readText() }).optString("body").trim()
        val bullets = body.lines().map { it.trim() }
            .filter { it.startsWith("-") || it.startsWith("*") || it.startsWith("•") }
            .map { it.trimStart('-', '*', '•', ' ') }
            .filter { it.isNotBlank() }
        bullets.ifEmpty { listOfNotNull(body.takeIf { it.isNotEmpty() && it.length < 600 }) }
    } finally {
        connection.disconnect()
    }
}

@Composable
fun TvWhatsNewHost() {
    val context = LocalContext.current
    val version = BuildConfig.VERSION_NAME
    var notes by remember { mutableStateOf<List<String>?>(null) }

    LaunchedEffect(version) {
        val lastSeen = TvWhatsNewStorage.lastSeen(context)
        if (lastSeen == version) return@LaunchedEffect
        // Test builds install fresh, so they show the box once to make it testable.
        val isUpdate = lastSeen != null || TvWhatsNewStorage.wasUpdatedSinceInstall(context) || BuildConfig.DEBUG
        if (!isUpdate) {
            TvWhatsNewStorage.setLastSeen(context, version)
            return@LaunchedEffect
        }
        val list = TvWhatsNewNotes.byVersion[version]
            ?: runCatching { releaseNotesFromGitHub(version) }.getOrDefault(emptyList())
        // Marked seen as it opens (Nuvio KE 1.1.1 fix): a box that fails to show can't close the
        // app again on the next start.
        TvWhatsNewStorage.setLastSeen(context, version)
        if (list.isNotEmpty()) notes = list
    }

    val current = notes ?: return
    val dismiss = {
        TvWhatsNewStorage.setLastSeen(context, version)
        notes = null
    }
    val buttonFocus = remember { FocusRequester() }
    Dialog(onDismissRequest = dismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Column(
                Modifier
                    .width(760.dp)
                    .clip(RoundedCornerShape(28.dp))
                    .background(Color(0xFF0B0F18))
                    .padding(36.dp),
            ) {
                Box(
                    Modifier
                        .clip(RoundedCornerShape(10.dp))
                        .background(Brush.linearGradient(listOf(Color(0xFF0A4DFF), Color(0xFF19A8FF))))
                        .padding(horizontal = 12.dp, vertical = 5.dp),
                ) {
                    Text("UPDATED TO $version", color = Color.Black, fontSize = 13.sp, fontWeight = FontWeight.ExtraBold, letterSpacing = 1.sp)
                }
                Spacer(Modifier.size(14.dp))
                Text("What's new in Kable Killers", color = Color.White, fontSize = 30.sp, fontWeight = FontWeight.ExtraBold)
                Spacer(Modifier.size(18.dp))
                Column(
                    Modifier.heightIn(max = 380.dp).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    current.forEach { note ->
                        Row(verticalAlignment = Alignment.Top) {
                            Box(Modifier.padding(top = 9.dp).size(9.dp).clip(CircleShape).background(Color(0xFF19A8FF)))
                            Spacer(Modifier.width(14.dp))
                            Text(note, color = Color.White.copy(alpha = 0.9f), fontSize = 19.sp, lineHeight = 26.sp)
                        }
                    }
                }
                Spacer(Modifier.size(26.dp))
                Card(
                    onClick = dismiss,
                    modifier = Modifier.fillMaxWidth().focusRequester(buttonFocus),
                    colors = CardDefaults.colors(containerColor = Color(0xFF19A8FF), focusedContainerColor = Color(0xFF19A8FF)),
                    shape = CardDefaults.shape(RoundedCornerShape(18.dp)),
                    border = CardDefaults.border(
                        focusedBorder = Border(border = BorderStroke(3.dp, Color.White), shape = RoundedCornerShape(18.dp)),
                    ),
                    scale = CardDefaults.scale(focusedScale = 1.02f),
                ) {
                    Box(Modifier.fillMaxWidth().padding(vertical = 16.dp), contentAlignment = Alignment.Center) {
                        Text("Got it", color = Color.Black, fontWeight = FontWeight.Bold, fontSize = 20.sp)
                    }
                }
            }
        }
        LaunchedEffect(Unit) { runCatching { buttonFocus.requestFocus() } }
    }
}
