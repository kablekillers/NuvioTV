package com.nuvio.tv.ui.screens.kkpicks

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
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
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nuvio.tv.core.scout.ScoutHomeRow
import com.nuvio.tv.domain.model.CatalogRow
import com.nuvio.tv.domain.model.ContentType
import com.nuvio.tv.domain.model.MetaPreview
import com.nuvio.tv.ui.components.BrandWordmark
import com.nuvio.tv.ui.components.CatalogRowSection
import com.nuvio.tv.ui.theme.NuvioTheme
import com.nuvio.tv.ui.util.BackHandler

/**
 * Kable Killers picks: "See all" on the Home row. For you (the profile's own picks), mood lists
 * and genre lists, a watch-stats strip and the profile's "Not for me" titles. Long-press a poster
 * (or press Menu) to rate it; trailers play on the focused poster like on Home.
 */
@Composable
fun KkPicksScreen(
    onNavigateToDetail: (id: String, type: String, addonBaseUrl: String) -> Unit,
    onBackPress: () -> Unit,
    viewModel: KkPicksViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    var rateTarget by remember { mutableStateOf<MetaPreview?>(null) }
    BackHandler { onBackPress() }
    val firstRow = remember { FocusRequester() }

    LazyColumn(
        modifier = Modifier.fillMaxSize().background(NuvioTheme.colors.Background),
        contentPadding = PaddingValues(top = 28.dp, bottom = 48.dp),
        verticalArrangement = Arrangement.spacedBy(18.dp),
    ) {
        item(key = "header") {
            Column(Modifier.padding(horizontal = 48.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    // Title: the Kable Killers wordmark.
                    BrandWordmark(modifier = Modifier.height(38.dp))
                }
                Text(
                    "Picked from what this profile watches, saves and rates. Long-press a poster to rate it: Loved, Liked or Not for me.",
                    color = NuvioTheme.colors.TextSecondary, fontSize = 14.sp
                )
            }
        }
        state.stats?.let { stats ->
            item(key = "stats") { StatsStrip(stats) }
        }
        // Movies and series picks, each in its own row.
        val forYouMovies = state.forYou.filter { it.type != com.nuvio.tv.domain.model.ContentType.SERIES }
        val forYouSeries = state.forYou.filter { it.type == com.nuvio.tv.domain.model.ContentType.SERIES }
        if (forYouMovies.isNotEmpty()) {
            item(key = "for_you_movies") {
                PicksRow(
                    key = "for_you_movies",
                    title = if (state.forYouIsGeneral) "Popular movies to get you started" else "Movies for you",
                    items = forYouMovies,
                    onNavigateToDetail = onNavigateToDetail,
                    onRate = { rateTarget = it },
                    modifier = Modifier.focusRequester(firstRow),
                )
            }
        }
        if (forYouSeries.isNotEmpty()) {
            item(key = "for_you_series") {
                PicksRow(
                    key = "for_you_series",
                    title = if (state.forYouIsGeneral) "Popular series to get you started" else "Series for you",
                    items = forYouSeries,
                    onNavigateToDetail = onNavigateToDetail,
                    onRate = { rateTarget = it },
                    modifier = if (forYouMovies.isEmpty()) Modifier.focusRequester(firstRow) else Modifier,
                )
            }
        }
        if (state.loading && state.moods.isEmpty() && state.forYou.isEmpty()) {
            item(key = "loading") {
                Text("Finding picks…", color = NuvioTheme.colors.TextSecondary, modifier = Modifier.padding(horizontal = 48.dp))
            }
        }
        state.moods.forEach { row ->
            item(key = row.key) { PicksRow(row.key, row.title, row.items, onNavigateToDetail, { rateTarget = it }) }
        }
        state.genres.forEach { row ->
            item(key = row.key) { PicksRow(row.key, row.title, row.items, onNavigateToDetail, { rateTarget = it }) }
        }
        if (state.hidden.isNotEmpty()) {
            item(key = "hidden") {
                Column(Modifier.padding(horizontal = 48.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Hidden from Kable Killers", color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.Bold)
                    Text("You marked these Not for me on this profile. Select one to let it be picked again.",
                        color = NuvioTheme.colors.TextSecondary, fontSize = 13.sp)
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        items(state.hidden, key = { it.contentId + it.tv }) { entry ->
                            Chip("${entry.name}  ✕") { viewModel.unhide(entry) }
                        }
                    }
                }
            }
        }
    }

    LaunchedEffect(state.forYou.isNotEmpty()) {
        if (state.forYou.isNotEmpty()) runCatching { firstRow.requestFocus() }
    }

    rateTarget?.let { target -> KkRateDialog(target) { rateTarget = null } }
}

@Composable
private fun PicksRow(
    key: String,
    title: String,
    items: List<MetaPreview>,
    onNavigateToDetail: (String, String, String) -> Unit,
    onRate: (MetaPreview) -> Unit,
    modifier: Modifier = Modifier,
) {
    CatalogRowSection(
        catalogRow = CatalogRow(
            addonId = ScoutHomeRow.ROW_ADDON_ID,
            addonName = "Kable Killers",
            addonBaseUrl = "",
            catalogId = key,
            catalogName = title,
            type = ContentType.MOVIE,
            rawType = "movie",
            items = items,
            hasMore = false,
        ),
        onItemClick = onNavigateToDetail,
        showSeeAll = false,
        showAddonName = false,
        showCatalogTypeSuffix = false,
        onItemLongPress = { item, _ -> onRate(item) },
        modifier = modifier,
    )
}

@Composable
private fun StatsStrip(stats: com.nuvio.tv.core.scout.KkWatchStats) {
    Row(
        modifier = Modifier.padding(horizontal = 48.dp).fillMaxWidth()
            .background(Color.White.copy(alpha = 0.05f), RoundedCornerShape(16.dp))
            .border(1.dp, Color.White.copy(alpha = 0.08f), RoundedCornerShape(16.dp))
            .padding(horizontal = 22.dp, vertical = 14.dp),
        horizontalArrangement = Arrangement.spacedBy(28.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.width(220.dp)) {
            Text("Level ${stats.level} · ${stats.levelTitle}", color = Color.White, fontSize = 17.sp, fontWeight = FontWeight.Bold)
            Box(Modifier.padding(top = 6.dp).fillMaxWidth().height(6.dp).clip(RoundedCornerShape(3.dp)).background(Color.White.copy(alpha = 0.12f))) {
                Box(Modifier.fillMaxWidth(stats.levelProgress).height(6.dp).background(NuvioTheme.colors.Secondary))
            }
            Text("${stats.xp} XP", color = NuvioTheme.colors.TextSecondary, fontSize = 12.sp, modifier = Modifier.padding(top = 4.dp))
        }
        Stat("${stats.hoursWatched}", "hours watched")
        Stat("${stats.filmsWatched}", "films")
        Stat("${stats.showsWatched}", "shows")
        Stat("${stats.episodesWatched}", "episodes")
    }
}

@Composable
private fun Stat(value: String, label: String) {
    Column {
        Text(value, color = Color.White, fontSize = 22.sp, fontWeight = FontWeight.ExtraBold)
        Text(label, color = NuvioTheme.colors.TextSecondary, fontSize = 12.sp)
    }
}

@Composable
private fun Chip(label: String, onClick: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    Text(
        label,
        color = if (focused) Color.Black else Color.White,
        fontSize = 14.sp,
        modifier = Modifier.clip(RoundedCornerShape(50))
            .background(if (focused) Color.White else Color.White.copy(alpha = 0.10f))
            .onFocusChanged { focused = it.isFocused }
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 8.dp)
    )
}
