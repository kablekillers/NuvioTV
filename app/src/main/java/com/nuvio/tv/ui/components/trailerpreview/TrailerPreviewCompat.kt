package com.nuvio.tv.ui.components.trailerpreview

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import com.nuvio.tv.ui.theme.NuvioPrimitives
import java.util.Locale

/**
 * Kable Killers stand-ins for the Nuvio KE design tokens and small components the ported trailer
 * preview uses (KE's marquee theme, meta row and key hints aren't in KK).
 */
internal object TrailerPreviewTokens {
    val cardRadius = 12.dp
    val ringWidth = 2.dp
    val tvSafeHorizontal = 48.dp
    val tvSafeVertical = 24.dp
    val cardLabel = TextStyle(fontSize = 15.sp, lineHeight = 20.sp, fontWeight = FontWeight.Medium)
    val heroTitleCompact = TextStyle(fontSize = 30.sp, lineHeight = 36.sp, fontWeight = FontWeight.Bold)
    val meta = TextStyle(fontSize = 16.sp, lineHeight = 20.sp, fontWeight = FontWeight.Medium)
    val onImage2 = Color.White.copy(alpha = 0.78f)
    val imdbYellow = Color(0xFFF5C518)
}

internal fun formatRatingScore(rating: Number?): String? =
    rating?.toDouble()?.takeIf { it > 0.0 }?.let { String.format(Locale.US, "%.1f", it) }

/** Year · genre · runtime · IMDb, one line. */
@Composable
internal fun MarqueeMetaRow(parts: List<String>, imdb: String?, modifier: Modifier = Modifier, shadow: Shadow? = null) {
    if (parts.isEmpty() && imdb == null) return
    val style = if (shadow == null) TrailerPreviewTokens.meta else TrailerPreviewTokens.meta.copy(shadow = shadow)
    Row(modifier = modifier, horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(
            text = parts.joinToString("  ·  "),
            style = style,
            color = TrailerPreviewTokens.onImage2,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        if (imdb != null) {
            Box(Modifier.background(TrailerPreviewTokens.imdbYellow, CircleShape).padding(horizontal = 6.dp, vertical = 1.dp)) {
                Text("IMDb", style = style.copy(fontSize = 12.sp, fontWeight = FontWeight.Black, shadow = null), color = Color.Black)
            }
            Text(imdb, style = style, color = TrailerPreviewTokens.onImage2, maxLines = 1)
        }
    }
}

/** A remote key and what it does (OK  Details). */
@Composable
internal fun DetailKeyHint(key: String, label: String, modifier: Modifier = Modifier) {
    Row(modifier = modifier, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Box(
            modifier = Modifier.height(26.dp).background(Color.White.copy(alpha = 0.16f), CircleShape).padding(horizontal = 10.dp),
            contentAlignment = Alignment.Center
        ) {
            Text(text = key, style = TextStyle(fontSize = 13.sp, fontWeight = FontWeight.Bold), color = NuvioPrimitives.white, maxLines = 1)
        }
        Text(text = label, style = TrailerPreviewTokens.cardLabel, color = TrailerPreviewTokens.onImage2, maxLines = 1)
    }
}
