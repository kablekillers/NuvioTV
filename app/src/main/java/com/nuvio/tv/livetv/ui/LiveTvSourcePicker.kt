package com.nuvio.tv.livetv.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nuvio.tv.livetv.KkLiveChannels
import com.nuvio.tv.livetv.KkPlayableSource
import com.nuvio.tv.livetv.KkSourcePins
import com.nuvio.tv.ui.screens.stream.LiveLinkChecker
import com.nuvio.tv.ui.theme.NuvioTheme
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull

@EntryPoint
@InstallIn(SingletonComponent::class)
internal interface KkSourcesEntryPoint {
    fun kkLiveChannels(): KkLiveChannels
}

/** A tested link: [working] true = plays, false = dead, null = couldn't tell; [height] measured from the HLS master. */
private data class SourceCheck(val working: Boolean?, val height: Int)

/**
 * A Kable Killers channel's sources: every link (iptv-org and each add-on's), each with its
 * add-on and real (measured) picture, tested here: "⚡ Working" first, sharpest first. Picking one
 * plays it and keeps it as this channel's source on this TV; "Automatic" goes back to the app's pick.
 */
@Composable
internal fun LiveTvSourcePicker(
    channelName: String,
    slug: String,
    onDismiss: () -> Unit,
    onPicked: () -> Unit,
    onMoreOptions: (() -> Unit)? = null,
) {
    val context = LocalContext.current
    val kk = remember {
        dagger.hilt.android.EntryPointAccessors.fromApplication(context.applicationContext, KkSourcesEntryPoint::class.java)
            .kkLiveChannels()
    }
    var sources by remember(slug) { mutableStateOf<List<KkPlayableSource>?>(null) }
    val checks = remember(slug) { mutableStateMapOf<String, SourceCheck>() }
    var pinned by remember(slug) { mutableStateOf(KkSourcePins.get(slug)) }
    val first = remember { FocusRequester() }
    LaunchedEffect(slug) {
        val found = runCatching { kk.sources(slug) }.getOrDefault(emptyList())
        sources = found
        val lanes = Semaphore(6)
        coroutineScope {
            found.map { source ->
                async {
                    lanes.withPermit {
                        val answer = withTimeoutOrNull(8_000) {
                            runCatching { LiveLinkChecker.probeOnce(source.url, source.headers) }.getOrNull()
                        }
                        checks[source.url] = SourceCheck(
                            answer,
                            LiveLinkChecker.measuredHeight(source.url, source.headers) ?: 0,
                        )
                    }
                }
            }.awaitAll()
        }
    }
    LaunchedEffect(sources) {
        if (sources != null) { delay(80); runCatching { first.requestFocus() } }
    }
    LiveDialog(onDismiss = onDismiss, width = 560.dp) {
        LiveText("$channelName · Sources", size = 20.sp, weight = FontWeight.Bold)
        LiveText(
            "Pick a sharper link. Your pick is kept for this channel on this TV.",
            color = NuvioTheme.colors.TextSecondary, size = 13.sp, maxLines = 2,
        )
        Spacer(Modifier.height(12.dp))
        val list = sources
        when {
            list == null -> {
                LiveText("Finding every link for this channel…", color = NuvioTheme.colors.TextSecondary, size = 15.sp)
                if (onMoreOptions != null) {
                    Spacer(Modifier.height(8.dp))
                    MenuItem("More channel options…", Modifier.focusRequester(first), onMoreOptions)
                }
            }
            else -> LazyColumn(Modifier.heightIn(max = 470.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                item {
                    SourceItem(
                        title = "Automatic (sharpest working link)",
                        detail = "Let the app pick",
                        selected = pinned == null,
                        modifier = Modifier.focusRequester(first),
                    ) {
                        KkSourcePins.set(slug, null); pinned = null; onPicked()
                    }
                }
                if (list.isEmpty()) item {
                    LiveText("No links found for this channel right now.", color = NuvioTheme.colors.TextSecondary, size = 14.sp)
                }
                // Working links first, sharpest picture first.
                val ordered = list.sortedWith(
                    compareBy<KkPlayableSource> {
                        when (checks[it.url]?.working) {
                            true -> 0
                            null -> 1
                            false -> 2
                        }
                    }.thenByDescending { checks[it.url]?.height?.takeIf { h -> h > 0 } ?: LiveLinkChecker.advertisedHeight(it.label) },
                )
                items(ordered, key = { it.url }) { source ->
                    val check = checks[source.url]
                    val height = check?.height?.takeIf { it > 0 } ?: LiveLinkChecker.advertisedHeight(source.label)
                    val status = when {
                        check == null -> "Checking…"
                        check.working == true -> "⚡ Working"
                        check.working == false -> "Not working"
                        else -> "Untested"
                    }
                    SourceItem(
                        title = source.origin + (if (height > 0) " · ${height}p" else ""),
                        detail = status + " · " + source.label.ifBlank { channelName },
                        selected = pinned == source.url,
                        dim = check?.working == false,
                        good = check?.working == true,
                    ) {
                        KkSourcePins.set(slug, source.url); pinned = source.url; onPicked()
                    }
                }
                if (onMoreOptions != null) {
                    item { MenuHeader("Channel") }
                    item { MenuItem("More channel options…", onClick = onMoreOptions) }
                }
            }
        }
    }
}

@Composable
private fun SourceItem(
    title: String,
    detail: String,
    selected: Boolean,
    modifier: Modifier = Modifier,
    dim: Boolean = false,
    good: Boolean = false,
    onClick: () -> Unit,
) {
    LiveFocusRow(modifier = modifier.fillMaxWidth(), selected = selected, onClick = onClick) { f ->
        Column(Modifier.fillMaxWidth()) {
            LiveText(
                (if (selected) "✓ " else "") + title,
                color = if (dim && !f) NuvioTheme.colors.TextTertiary else focusedTextColor(f),
                size = 16.sp, weight = FontWeight.SemiBold,
            )
            LiveText(
                detail,
                color = if (good) Color(0xFF4ADE80) else NuvioTheme.colors.TextSecondary,
                size = 12.sp, marquee = f,
            )
        }
    }
}
