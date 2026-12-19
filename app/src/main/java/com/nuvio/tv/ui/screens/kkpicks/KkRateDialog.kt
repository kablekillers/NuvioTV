package com.nuvio.tv.ui.screens.kkpicks

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.tv.material3.Button
import androidx.tv.material3.Text
import com.nuvio.tv.core.scout.ScoutRating
import com.nuvio.tv.domain.model.MetaPreview
import com.nuvio.tv.ui.components.NuvioDialog
import com.nuvio.tv.ui.screens.detail.ScoutRateViewModel
import com.nuvio.tv.ui.theme.NuvioTheme

/** The Kable Killers rating choices as the TV shows them, strongest first. */
val KkRatingChoices = listOf(
    ScoutRating.LOVE to "Loved",
    ScoutRating.LIKE to "Liked",
    ScoutRating.NOT_FOR_ME to "Not for me",
)

/**
 * Loved / Liked / Not for me for one title, on this profile only. Not for me hides it from this
 * profile's Kable Killers picks. Choosing the current rating again clears it.
 */
@Composable
fun KkRateDialog(item: MetaPreview, onDismiss: () -> Unit) {
    val tv = !item.apiType.equals("movie", ignoreCase = true)
    val viewModel: ScoutRateViewModel = hiltViewModel(key = "kk-rate-${item.apiType}-${item.id}")
    val rating by viewModel.rating.collectAsState()
    LaunchedEffect(item.id) { viewModel.bind(item.id, item.id.takeIf { it.startsWith("tt") }, tv, item.name) }
    val first = remember { FocusRequester() }
    NuvioDialog(
        onDismiss = onDismiss,
        title = item.name,
        subtitle = "Rate it for this profile's Kable Killers picks."
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(NuvioTheme.spacing.sm)) {
            KkRatingChoices.forEachIndexed { index, (choice, label) ->
                Button(
                    onClick = {
                        viewModel.choose(if (rating == choice) null else choice)
                        onDismiss()
                    },
                    modifier = Modifier.fillMaxWidth().then(if (index == 0) Modifier.focusRequester(first) else Modifier)
                ) { Text(if (rating == choice) "$label ✓  (press to clear)" else label) }
            }
        }
    }
    LaunchedEffect(Unit) { runCatching { first.requestFocus() } }
}

/** Kable Killers rating buttons inside the poster long-press menus (Home and elsewhere). */
@Composable
fun KkPosterRateButtons(itemId: String, apiType: String, name: String) {
    if (!(apiType.equals("movie", true) || apiType.equals("series", true) || apiType.equals("tv", true))) return
    val tv = !apiType.equals("movie", ignoreCase = true)
    val viewModel: ScoutRateViewModel = hiltViewModel(key = "kk-rate-$apiType-$itemId")
    val rating by viewModel.rating.collectAsState()
    val visible by viewModel.visible.collectAsState()
    LaunchedEffect(itemId) { viewModel.bind(itemId, itemId.takeIf { it.startsWith("tt") }, tv, name) }
    if (!visible) return
    KkRatingChoices.forEach { (choice, label) ->
        Button(
            onClick = { viewModel.choose(if (rating == choice) null else choice) },
            modifier = Modifier.fillMaxWidth(),
        ) { Text(if (rating == choice) "Kable Killers: $label ✓" else "Kable Killers: $label") }
    }
}
