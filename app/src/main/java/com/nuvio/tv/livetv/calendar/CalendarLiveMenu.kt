package com.nuvio.tv.livetv.calendar

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import com.nuvio.tv.R
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nuvio.tv.livetv.ui.LIVE_RED
import com.nuvio.tv.livetv.ui.LiveDialog
import com.nuvio.tv.livetv.ui.LiveFocusRow
import com.nuvio.tv.livetv.ui.LiveTag
import com.nuvio.tv.livetv.ui.LiveText
import com.nuvio.tv.livetv.ui.focusedTextColor
import com.nuvio.tv.livetv.ui.formatClock
import com.nuvio.tv.ui.theme.NuvioTheme
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import com.nuvio.tv.livetv.record.LiveTvNotice
import java.time.LocalDate
import java.time.temporal.ChronoUnit

/** One line in a Calendar menu. [hint]: a quieter second line. */
internal data class MenuAction(val text: String, val hint: String? = null, val onClick: () -> Unit)

/** What the Live TV options do; the screen showing them decides how (it knows the navigation). */
internal class LiveMenuHandlers(
    val watch: () -> Unit,
    val fromStart: () -> Unit,
    val record: () -> Unit,
    val series: () -> Unit,
    val remind: () -> Unit,
    val choose: () -> Unit,
    val waitRecord: () -> Unit,
    val waitRemind: () -> Unit,
    val playRecording: (() -> Unit)? = null,
    /** "Set the channel for this show" (TV shows): opens the channel search. */
    val setChannel: (() -> Unit)? = null,
    /** The channel you set for the show, if any (its name). */
    val myChannel: String? = null
)

/**
 * The Live TV options for an episode (or a movie airing): watch it live or from the start,
 * record it or every new episode, a reminder, the channel, a recording already made, and, for
 * an episode further ahead than your guide goes, "when it's in my guide" plans.
 */
internal fun liveActions(
    e: CalendarEntry,
    st: CalendarLiveStatus,
    channels: List<CalendarGuideHit>,
    best: CalendarGuideHit?,
    now: Long,
    use24h: Boolean,
    canWait: Boolean,
    h: LiveMenuHandlers
): List<MenuAction> = buildList {
    val onNow = channels.firstOrNull { it == best && now in it.startMs until it.stopMs } ?: channels.firstOrNull { now in it.startMs until it.stopMs }
    val replay = channels.firstOrNull { it.catchup && it.startMs <= now }
    // Already aired: nothing about this airing can be recorded or picked any more; only the
    // show-wide things (every new episode, the show's channel) still mean something.
    val over = e.airMs?.let { it + (e.runtimeMin ?: 30) * 60_000L <= now } ?: e.day.isBefore(java.time.LocalDate.now())
    if (onNow != null) add(MenuAction("Watch live on ${onNow.channelName}", if (channels.size > 1) "Or choose the channel below" else null, h.watch))
    if (replay != null) add(MenuAction("Watch from the start", "Through ${replay.channelName}'s catch-up", h.fromStart))
    if (st.recordedId != null && h.playRecording != null) add(MenuAction("Play the recording", null, h.playRecording))
    if (best != null && best.stopMs > now) {
        add(
            if (st.recording) MenuAction("Cancel the recording", null, h.record)
            else MenuAction("Record this ${when (e.kind) { CalendarKind.MOVIE -> "movie"; CalendarKind.GAME -> "game"; else -> "episode" }}",
                "On ${best.channelName} · ${whenLabel(best.startMs, now, use24h)}", h.record)
        )
    }
    if (e.kind == CalendarKind.EPISODE) {
        add(
            if (st.series) MenuAction("Stop recording new episodes", "Recordings already made are kept", h.series)
            else MenuAction("Record every new episode",
                if (over) "From now on: each new one, as it shows up in your guide (not repeats)" else "Each new one, as it shows up in your guide (not repeats)", h.series)
        )
    }
    if (best != null && best.startMs > now) {
        add(if (st.reminder) MenuAction("Cancel the reminder", null, h.remind) else MenuAction("Remind me when it starts", "A message a minute before, with Watch", h.remind))
    }
    if (!over && (e.kind != CalendarKind.GAME || channels.size > 1) && (channels.isEmpty() || channels.any { it.stopMs > now })) {
        add(
            MenuAction(
                "Choose the channel",
                when (channels.size) {
                    0 -> "Not found in your guide: search all your channels"
                    1 -> "Found on 1 of your channels · or search all of them"
                    else -> "Found on ${channels.size} of your channels · or search all of them"
                },
                h.choose
            )
        )
    }
    if (h.setChannel != null && e.kind == CalendarKind.EPISODE && !e.streaming) {
        add(
            MenuAction(
                if (h.myChannel != null) "Change the channel for this show" else "Set the channel for this show",
                if (h.myChannel != null) "Now: ${h.myChannel} (pick \"Use the guide's channels\" to undo)"
                else "When it isn't found in your guide, or on the wrong channel",
                h.setChannel
            )
        )
    }
    if (canWait || st.waitRecord || st.waitRemind) {
        add(
            if (st.waitRecord) MenuAction("Don't record it when it's in my guide", null, h.waitRecord)
            else MenuAction("Record it when it's in my guide", "Your guide doesn't go that far ahead yet: it's set the moment it does", h.waitRecord)
        )
        add(
            if (st.waitRemind) MenuAction("Don't remind me when it's in my guide", null, h.waitRemind)
            else MenuAction("Remind me when it's in my guide", null, h.waitRemind)
        )
    }
}

/** "Tonight 10:00 PM", "Tomorrow 9:00 PM", "Fri 8:00 PM", "Now". */
internal fun whenLabel(ms: Long, now: Long, use24h: Boolean): String {
    if (ms <= now) return "now"
    val day = java.time.Instant.ofEpochMilli(ms).atZone(java.time.ZoneId.systemDefault()).toLocalDate()
    val d = ChronoUnit.DAYS.between(LocalDate.now(), day)
    val clock = formatClock(ms, use24h)
    return when (d) {
        0L -> "today $clock"
        1L -> "tomorrow $clock"
        in 2L..6L -> day.format(java.time.format.DateTimeFormatter.ofPattern("EEE")) + " " + clock
        else -> day.format(java.time.format.DateTimeFormatter.ofPattern("EEE MMM d")) + " " + clock
    }
}

/** Little tags for where an entry stands with Live TV: REC, SERIES, REMINDER, WAITING FOR GUIDE, RECORDED. */
@Composable
internal fun LiveBadges(st: CalendarLiveStatus, compact: Boolean = false) {
    val dim = Color.Black.copy(alpha = 0.78f)
    Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
        if (st.recording) LiveTag("● REC", LIVE_RED, Color.White)
        if (st.series) LiveTag(if (compact) "SERIES" else "● SERIES", if (st.recording) dim else LIVE_RED.copy(alpha = 0.85f), Color.White)
        if (st.reminder) LiveTag(if (compact) "⏰" else "⏰ REMINDER", dim, Color.White)
        if (st.waitRecord || st.waitRemind) LiveTag(if (compact) "WAITING" else "WAITING FOR GUIDE", dim, Color(0xFFFFD27A))
        if (st.recordedId != null) LiveTag("▶ RECORDED", Color(0xFF1C6B45), Color.White)
    }
}

/** A Calendar menu in Live TV's glass dialog: a heading, then [actions] (the first one highlighted). */
@Composable
internal fun CalendarMenu(
    kicker: String?,
    title: String,
    subtitle: String?,
    status: CalendarLiveStatus?,
    actions: List<MenuAction>,
    onDismiss: () -> Unit,
    footer: (@Composable () -> Unit)? = null
) {
    val first = remember { FocusRequester() }
    LaunchedEffect(Unit) { delay(80); runCatching { first.requestFocus() } }
    LiveDialog(onDismiss = onDismiss, width = 560.dp) {
        kicker?.let { LiveText(it, size = 11.sp, weight = FontWeight.Bold, color = NuvioTheme.colors.TextSecondary) }
        LiveText(title, size = 21.sp, weight = FontWeight.Bold, maxLines = 2)
        subtitle?.let { LiveText(it, size = 13.sp, color = NuvioTheme.colors.TextSecondary, maxLines = 2) }
        if (status != null && status != CalendarLiveStatus()) {
            Spacer(Modifier.height(6.dp))
            LiveBadges(status)
        }
        Spacer(Modifier.height(10.dp))
        LazyColumn(Modifier.heightIn(max = 430.dp)) {
            itemsIndexed(actions) { i, a ->
                LiveFocusRow(
                    modifier = Modifier.fillMaxWidth().then(if (i == 0) Modifier.focusRequester(first) else Modifier),
                    onClick = a.onClick
                ) { focused ->
                    Column {
                        LiveText(a.text, size = 15.sp, weight = if (focused) FontWeight.SemiBold else FontWeight.Medium, color = focusedTextColor(focused))
                        a.hint?.let { LiveText(it, size = 12.sp, color = focusedTextColor(focused).copy(alpha = 0.65f), maxLines = 2) }
                    }
                }
            }
            if (footer != null) item { footer() }
        }
    }
}

/**
 * Pick the channel: every one of yours found showing it (best match first, this very episode,
 * favorites and later feeds marked), the channel saved for its network (with Forget), and a
 * search of all your channels for one that wasn't found.
 */
@Composable
internal fun ChannelPicker(
    entry: CalendarEntry,
    record: Boolean,
    options: List<CalendarGuideHit>,
    now: Long,
    use24h: Boolean,
    pickedKey: String?,
    isRecording: (CalendarGuideHit) -> Boolean,
    onDismiss: () -> Unit,
    /** The channel, whether to always use it for this network, and whether to record it (hold OK). */
    onPick: (CalendarGuideHit, Boolean, Boolean) -> Unit,
    /** A channel's name, with its group when another of yours has the same name. */
    label: (CalendarGuideHit) -> String = { it.channelName },
    /** "Always using Comedy Central · UK | Entertainment for Comedy Central" (null: nothing saved). */
    savedText: String? = null,
    onForget: (() -> Unit)? = null,
    /** Opens the search of all your channels (it sets the channel for the show). */
    onSearchAll: (() -> Unit)? = null
) {
    var always by remember { mutableStateOf(pickedKey != null) }
    val first = remember { FocusRequester() }
    LaunchedEffect(Unit) { delay(80); runCatching { first.requestFocus() } }
    LiveDialog(onDismiss = onDismiss, width = 600.dp) {
        LiveText(if (record) "RECORD · CHOOSE THE CHANNEL" else "WATCH · CHOOSE THE CHANNEL", size = 11.sp, weight = FontWeight.Bold, color = NuvioTheme.colors.TextSecondary)
        LiveText(entry.title, size = 21.sp, weight = FontWeight.Bold, maxLines = 2)
        LiveText(
            listOfNotNull(
                entry.episodeCode,
                entry.airMs?.let { whenLabel(it, now, use24h).replaceFirstChar { c -> c.uppercase() } },
                if (options.isEmpty()) stringResource(R.string.iptv_cal_not_in_guide) else stringResource(R.string.iptv_cal_found_on, options.size)
            ).joinToString(" · "),
            size = 13.sp, color = NuvioTheme.colors.TextSecondary
        )
        Spacer(Modifier.height(10.dp))
        // The first row gets the focus: the saved choice, else the best channel, else the search.
        val savedRow = savedText != null && onForget != null
        LazyColumn(Modifier.heightIn(max = 440.dp)) {
            if (savedRow) item {
                LiveFocusRow(modifier = Modifier.fillMaxWidth().focusRequester(first), onClick = { onForget?.invoke() }) { focused ->
                    Column(Modifier.weight(1f)) {
                        LiveText(savedText, size = 13.sp, weight = FontWeight.SemiBold, color = focusedTextColor(focused), maxLines = 2)
                        LiveText(stringResource(R.string.iptv_cal_forget), size = 11.sp, color = focusedTextColor(focused).copy(alpha = 0.65f))
                    }
                }
            }
            if (options.isEmpty()) item {
                LiveText(
                    stringResource(R.string.iptv_cal_none_found),
                    size = 13.sp, color = NuvioTheme.colors.TextSecondary, maxLines = 3, modifier = Modifier.padding(12.dp)
                )
            }
            itemsIndexed(options) { i, h ->
                val onNow = now in h.startMs until h.stopMs
                LiveFocusRow(
                    modifier = Modifier.fillMaxWidth().then(if (!savedRow && i == 0) Modifier.focusRequester(first) else Modifier),
                    onClick = { onPick(h, always, false) },
                    onLongClick = { onPick(h, always, true) }
                ) { focused ->
                    Box(Modifier.size(width = 52.dp, height = 32.dp), contentAlignment = Alignment.Center) {
                        com.nuvio.tv.livetv.ui.ChannelLogo(h.channelLogo, 28.dp)
                    }
                    Column(Modifier.weight(1f)) {
                        LiveText(h.channelName, size = 15.sp, weight = FontWeight.Bold, color = focusedTextColor(focused).copy(alpha = if (h.later && !focused) 0.65f else 1f))
                        LiveText(
                            listOfNotNull(
                                h.group ?: h.playlist,
                                if (h.favorite) stringResource(R.string.iptv_cal_favorite) else null,
                                if (h.catchup) stringResource(R.string.iptv_cal_catchup) else null,
                                when {
                                    onNow -> stringResource(R.string.iptv_cal_on_now)
                                    h.later -> stringResource(R.string.iptv_cal_airs_at, formatClock(h.startMs, use24h))
                                    else -> stringResource(R.string.iptv_cal_starts_at, formatClock(h.startMs, use24h))
                                }
                            ).joinToString(" · "),
                            size = 12.sp, color = focusedTextColor(focused).copy(alpha = 0.7f), maxLines = 2
                        )
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        if (isRecording(h)) LiveTag("● REC", LIVE_RED, Color.White)
                        when {
                            h.mine -> LiveTag(stringResource(R.string.iptv_cal_your_channel), Color.White.copy(alpha = 0.16f), focusedTextColor(focused))
                            h.channelKey == pickedKey -> LiveTag(stringResource(R.string.iptv_cal_your_channel), Color.White.copy(alpha = 0.16f), focusedTextColor(focused))
                            i == 0 && !h.later -> LiveTag(stringResource(R.string.iptv_cal_best_match), Color.White.copy(alpha = 0.16f), focusedTextColor(focused))
                            h.later -> LiveTag(stringResource(R.string.iptv_cal_later), Color.White.copy(alpha = 0.16f), focusedTextColor(focused))
                            else -> Unit
                        }
                        if (h.confirmed) LiveTag(stringResource(R.string.iptv_cal_this_episode), Color(0xFF1C6B45), Color.White)
                    }
                }
            }
            if (entry.network != null && options.isNotEmpty()) item {
                LiveFocusRow(modifier = Modifier.fillMaxWidth().padding(top = 6.dp), onClick = { always = !always }) { focused ->
                    SwitchMark(always)
                    Spacer(Modifier.width(4.dp))
                    LiveText(stringResource(R.string.iptv_cal_always_use, entry.title), size = 14.sp, color = focusedTextColor(focused))
                }
            }
            if (onSearchAll != null) item {
                LiveFocusRow(modifier = Modifier.fillMaxWidth().then(if (options.isEmpty() && !savedRow) Modifier.focusRequester(first) else Modifier), onClick = onSearchAll) { focused ->
                    Column {
                        LiveText(stringResource(R.string.iptv_cal_search_all), size = 15.sp, weight = FontWeight.SemiBold, color = focusedTextColor(focused))
                        LiveText(stringResource(R.string.iptv_cal_search_all_help), size = 11.sp, color = focusedTextColor(focused).copy(alpha = 0.65f))
                    }
                }
            }
            if (options.isNotEmpty()) item {
                LiveText(
                    if (record) stringResource(R.string.iptv_cal_ok_records)
                    else stringResource(R.string.iptv_cal_ok_watches),
                    size = 12.sp, color = NuvioTheme.colors.TextSecondary, maxLines = 2,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
                )
            }
        }
    }
}

/** A small on/off switch. */
@Composable
internal fun SwitchMark(on: Boolean) {
    Box(
        Modifier.size(width = 34.dp, height = 19.dp).clip(RoundedCornerShape(50))
            .background(if (on) Color(0xFF2E7D4F) else Color.White.copy(alpha = 0.22f)),
        contentAlignment = if (on) Alignment.CenterEnd else Alignment.CenterStart
    ) { Box(Modifier.padding(2.dp).size(15.dp).clip(RoundedCornerShape(50)).background(Color.White)) }
}

/**
 * Type part of a channel's name and pick it: that channel is used for the show from now on
 * (like Fix Channel in Sports), whatever the guide calls the show.
 */
@Composable
internal fun ShowChannelPicker(
    title: String,
    initial: String,
    channels: List<com.nuvio.tv.livetv.model.LiveChannel>,
    hasPick: Boolean,
    onPick: (com.nuvio.tv.livetv.model.LiveChannel?) -> Unit,
    onDismiss: () -> Unit
) {
    var q by remember { mutableStateOf(initial) }
    fun norm(x: String) = x.lowercase().filter { it.isLetterOrDigit() }
    val list = remember(q, channels) {
        val n = norm(q)
        if (n.length < 2) emptyList() else channels.asSequence().filter { norm(it.name).contains(n) }.take(80).toList()
    }
    val field = remember { FocusRequester() }
    val firstResult = remember { FocusRequester() }
    val keyboard = androidx.compose.ui.platform.LocalSoftwareKeyboardController.current
    LaunchedEffect(Unit) { delay(80); runCatching { if (initial.isBlank()) field.requestFocus() else firstResult.requestFocus() } }
    LiveDialog(onDismiss = onDismiss, width = 620.dp) {
        LiveText(stringResource(R.string.iptv_cal_channel_for_show), size = 11.sp, weight = FontWeight.Bold, color = NuvioTheme.colors.TextSecondary)
        LiveText(title, size = 20.sp, weight = FontWeight.Bold, maxLines = 2)
        LiveText(stringResource(R.string.iptv_cal_channel_help),
            size = 12.sp, color = NuvioTheme.colors.TextSecondary, maxLines = 2)
        Spacer(Modifier.height(10.dp))
        com.nuvio.tv.livetv.ui.LiveTextField(
            value = q, onValueChange = { q = it }, hint = stringResource(R.string.iptv_cal_type_channel), focusRequester = field,
            onDone = {
                keyboard?.hide()
                if (list.isNotEmpty()) runCatching { firstResult.requestFocus() }
            }
        )
        Spacer(Modifier.height(8.dp))
        LazyColumn(Modifier.heightIn(max = 360.dp)) {
            if (hasPick) item {
                LiveFocusRow(modifier = Modifier.fillMaxWidth(), onClick = { onPick(null) }) { focused ->
                    LiveText(stringResource(R.string.iptv_cal_use_guide), size = 15.sp, weight = FontWeight.SemiBold, color = focusedTextColor(focused))
                }
            }
            if (q.trim().length >= 2 && list.isEmpty()) item {
                LiveText(stringResource(R.string.iptv_cal_no_channel_names), size = 13.sp, color = NuvioTheme.colors.TextSecondary, modifier = Modifier.padding(12.dp))
            }
            itemsIndexed(list) { i, ch ->
                LiveFocusRow(
                    modifier = Modifier.fillMaxWidth().then(if (i == 0) Modifier.focusRequester(firstResult) else Modifier),
                    onClick = { onPick(ch) }
                ) { focused ->
                    Box(Modifier.size(width = 52.dp, height = 30.dp), contentAlignment = Alignment.Center) {
                        com.nuvio.tv.livetv.ui.ChannelLogo(ch.logo, 26.dp)
                    }
                    Column(Modifier.weight(1f)) {
                        LiveText(ch.name, size = 15.sp, weight = FontWeight.SemiBold, color = focusedTextColor(focused))
                        LiveText(ch.sourceName, size = 11.sp, color = focusedTextColor(focused).copy(alpha = 0.65f))
                    }
                }
            }
        }
    }
}

// -------------------------------------------------------------------- Live TV options outside the Calendar

/** Which of the Live TV pop-ups is open, for which episode. */
@androidx.compose.runtime.Stable
internal class LiveMenuState {
    var entry by mutableStateOf<CalendarEntry?>(null)
    var menu by mutableStateOf(false)
    /** The channel list is open (true: to record, false: to watch). */
    var picker by mutableStateOf<Boolean?>(null)
    var search by mutableStateOf(false)
}

