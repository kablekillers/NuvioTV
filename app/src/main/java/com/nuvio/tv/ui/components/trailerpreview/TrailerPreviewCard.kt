package com.nuvio.tv.ui.components.trailerpreview

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import com.nuvio.tv.domain.model.ContentType
import com.nuvio.tv.domain.model.MetaPreview

/**
 * Kable Killers glue for Nuvio KE's card trailer preview: a focused movie/series poster registers
 * with the app-level host, tells it where it is on screen, and steps aside (alpha 0) while the
 * overlay plays its trailer over it, then grows into the panel. Like KE's grid form.
 *
 * [enabled] false for cards that must never preview (Continue Watching, placeholders, folders, or a
 * card already playing KK's own expanded-card trailer).
 */
@Composable
internal fun Modifier.trailerPreviewCard(
    item: MetaPreview?,
    focused: Boolean,
    enabled: Boolean = true,
    onOpen: () -> Unit
): Modifier {
    val preview = LocalTrailerPreview.current ?: return this
    if (!LocalTrailerPreviewEnabled.current || !enabled || item == null || !focused) return this
    if (item.type != ContentType.MOVIE && item.type != ContentType.SERIES) return this
    if (item.id.startsWith("__placeholder") || item.name.isBlank()) return this

    // Kable Killers: keyed by title and year, not id. Home swaps a card's id while it fills in
    // details (and redraws its rows), which re-armed the preview over and over ("arm › arm › arm")
    // so it never got as far as looking up the trailer.
    val year = item.releaseInfo?.let { Regex("""\b(19|20)\d{2}\b""").find(it)?.value }.orEmpty()
    val candidate = remember(item.id, item.type, item.name, year) {
        TrailerPreviewCandidate(
            key = "${item.apiType}:${item.name.trim().lowercase()}:$year",
            itemId = item.id,
            title = item.name,
            releaseInfo = item.releaseInfo,
            apiType = item.apiType,
            fallbackYtId = item.trailerYtIds.firstOrNull(),
            genre = item.genres.firstOrNull(),
            runtime = item.runtime,
            imdbRating = item.imdbRating
        )
    }
    val cardMode = preview.cardMode.value
    val latestOnOpen by rememberUpdatedState(onOpen)
    DisposableEffect(candidate.key, cardMode) {
        val token = preview.register(candidate) { latestOnOpen() }
        onDispose { preview.unregister(token) }
    }
    val state = preview.state.value
    val playing = state != null && state.candidate.key == candidate.key && state.stage != TrailerPreviewStage.LOADING
    val loading = preview.loadingKey.value == candidate.key ||
        (state?.candidate?.key == candidate.key && state.stage == TrailerPreviewStage.LOADING)
    if (!playing && !loading) return this
    return this
        .onGloballyPositioned { coordinates ->
            if (!coordinates.isAttached) return@onGloballyPositioned
            val position = coordinates.positionInRoot()
            val anchor = TrailerPreviewAnchor(
                key = candidate.key,
                boundsInRoot = Rect(
                    position.x,
                    position.y,
                    position.x + coordinates.size.width,
                    position.y + coordinates.size.height
                ),
                grid = true,
                accent = KK_ACCENT
            )
            if (playing) preview.pushAnchor(anchor) else preview.pushLoadingAnchor(anchor)
        }
        .then(if (playing) Modifier.graphicsLayer { alpha = 0f } else Modifier)
}

private val KK_ACCENT = Color(0xFFD4AF37)
