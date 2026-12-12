package com.nuvio.tv.livetv.ui

import com.nuvio.tv.livetv.data.LiveTvRepository
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.runtime.produceState
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.layout.ContentScale
import coil3.compose.AsyncImage
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import kotlinx.coroutines.delay
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import com.nuvio.tv.R
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nuvio.tv.livetv.model.EpgProgram
import com.nuvio.tv.livetv.model.LiveChannel
import com.nuvio.tv.ui.theme.NuvioTheme

data class LiveSearchHit(
    val channel: LiveChannel,
    /** The program to show on the card: what's on now, or the upcoming show that matched. */
    val program: EpgProgram?,
    val matchedProgram: Boolean
)

class LiveTvSearchResults(
    val hits: List<LiveSearchHit>,
    val use24h: Boolean,
    val open: (LiveSearchHit) -> Unit,
    val posterFor: suspend (LiveSearchHit) -> String?,
    internal val viewModel: LiveTvViewModel? = null,
    /** Playlist id -> name, shown on each card when you have more than one playlist. */
    val playlistNames: Map<String, String> = emptyMap(),
    /** The channel playing behind the search (picked once with OK), or null. */
    val previewKey: String? = null,
    /** Plays [LiveSearchHit] behind the search (TiviMate style); OK again on it goes full screen. */
    val preview: (LiveSearchHit) -> Unit = {}
)

private const val MAX_HITS = 200
private const val UPCOMING_WINDOW_MS = 6L * 60 * 60 * 1000

/** Words after a channel's name that only say which copy it is (its quality). */
private val QUALITY_WORDS = setOf("hd", "fhd", "uhd", "sd", "4k", "hevc", "h265", "backup", "1080p", "720p")

/** How good this copy is, best first: 4K, then FHD, HD, no tag, SD, and backups last. */
private fun qualityRank(name: String): Int {
    val words = name.lowercase().split(' ', '-', '_', '|', ':', '(', ')', '[', ']').filter { it.isNotEmpty() }.toSet()
    return when {
        "backup" in words -> 5
        words.any { it == "4k" || it == "uhd" || it == "2160p" } -> 0
        words.any { it == "fhd" || it == "1080p" } -> 1
        words.any { it == "hd" || it == "720p" || it == "hevc" || it == "h265" } -> 2
        "sd" in words -> 4
        else -> 3
    }
}

/**
 * Hands a program title from Live TV to Nuvio's search screen, which picks it up once and
 * runs the search. From there the normal detail page streams it through your addons / debrid.
 */
object LiveTvSearchBridge {
    /**
     * Where search was opened from: the guide ([GUIDE]: its Search button, the Search key or
     * the channel menu), On Demand ([ON_DEMAND]), or anywhere else ([HOME]: everything shows).
     * What the guide and On Demand show is set in Live TV settings. Back to [HOME] when the
     * search screen closes.
     */
    val origin = kotlinx.coroutines.flow.MutableStateFlow(HOME)
    const val HOME = "home"
    const val GUIDE = "guide"
    const val ON_DEMAND = "ondemand"

    /** The title waiting to be searched, or null. The search screen collects this. */
    val pending = kotlinx.coroutines.flow.MutableStateFlow<String?>(null)

    fun request(programTitle: String) {
        pending.value = cleanTitle(programTitle).ifBlank { programTitle.trim() }
    }

    fun consume(): String? = pending.value.also { pending.value = null }

    private val leadingTags = Regex("""^\s*(new|live|premiere|repeat|re-?run|encore|movie|film)\s*[:!\-–]\s*""", RegexOption.IGNORE_CASE)
    private val bracketed = Regex("""\s*[\[(][^\])]*[\])]\s*""")
    private val episodeCode = Regex("""\b[Ss]\d{1,2}\s*[Ee]\d{1,3}\b""")
    private val trailingEpisode = Regex("""\s*[-:–]\s*(episode|ep\.?|part)\s*\d+.*$""", RegexOption.IGNORE_CASE)

    /** "24/7", "24-7", "24/7:", "24x7", "(24/7)"… (marks a channel, never part of a show's name). */
    private val twentyFourSeven = Regex("""(?i)[\[(]?\b24\s*[/\\|\-x]?\s*7\b[\])]?\s*[:|\-–]?""")

    /** "(2012)" or "[2018]" at the end of a title: its release year, not part of the name. */
    private val trailingYear = Regex("""\s*[(\[]\s*((?:19|20)\d{2})\s*[)\]]\s*$""")

    /** The release year a title ends with ("American Pie: Reunion (2012)" -> 2012), if any. */
    internal fun yearInTitle(raw: String): Int? = trailingYear.find(raw.trim())?.groupValues?.get(1)?.toIntOrNull()

    /**
     * Small raised letters some providers put in titles and names ("ᴸᴵⱽᴱ", "ᴺᴱᵂ", "ᴴᴰ", "ʟɪᴠᴇ"):
     * superscript and small-capital letters, as one string of ordinary letters per run.
     */
    private const val SMALL = "ᴬᴮᴰᴱᴳᴴᴵᴶᴷᴸᴹᴺᴼᴾᴿᵀᵁⱽᵂᵃᵇᶜᵈᵉᶠᵍʰⁱʲᵏˡᵐⁿᵒᵖʳˢᵗᵘᵛʷˣʸᶻᶦᶫᶰᶸᴀʙᴄᴅᴇꜰɢʜɪᴊᴋʟᴍɴᴏᴘʀꜱᴛᴜᴠᴡʏᴢ⁰¹²³⁴⁵⁶⁷⁸⁹⁺"
    private const val PLAIN = "abdeghijklmnoprtuvwabcdefghijklmnoprstuvwxyzilnuabcdefghijklmnoprstuvwyz0123456789+"
    private val smallRun = Regex("[$SMALL]+(?:\\s*[$SMALL]+)*")

    private fun plainOf(run: String): String = buildString {
        run.forEach { ch -> val i = SMALL.indexOf(ch); if (i >= 0) append(PLAIN[i]) }
    }

    /** The small raised words in [raw], as plain lower-case words ("ᴸᴵⱽᴱ" -> "live"). */
    internal fun smallWords(raw: String): List<String> = smallRun.findAll(raw).map { plainOf(it.value) }.toList()

    /** [raw] without the small raised words in [words] ("ᴸᴵⱽᴱ" when [words] has "live"). */
    internal fun withoutSmallWords(raw: String, words: Set<String>): String =
        if (raw.none { it in SMALL }) raw
        else raw.replace(smallRun) { m -> if (plainOf(m.value) in words) " " else m.value }.replace(Regex("\\s+"), " ").trim()

    /** [raw] without its small raised letters ("Monday Night Football ᴸᴵⱽᴱ" -> "Monday Night Football"). */
    internal fun withoutSmallMarks(raw: String): String =
        if (raw.none { it in SMALL }) raw else raw.replace(smallRun, " ").replace(Regex("\\s+"), " ").trim()

    internal fun cleanTitle(raw: String): String {
        // Small raised "ᴸᴵⱽᴱ" / "ᴺᴱᵂ" / "ᴴᴰ" marks aren't part of the name: searching with them
        // in found nothing, so those shows got no poster.
        var t = withoutSmallMarks(raw).trim().replace(trailingYear, "").replace(twentyFourSeven, " ")
        repeat(2) { t = t.replace(leadingTags, "") }
        t = t.replace(bracketed, " ")
            .replace(episodeCode, " ")
            .replace(trailingEpisode, "")
        return t.replace(Regex("""\s+"""), " ").trim().trimEnd(':', '-', '–').trim()
    }
}


/** What a search shows: Live TV, Nuvio's movies and series, your provider's On Demand. */
data class SearchScope(
    val live: Boolean,
    val catalog: Boolean,
    val onDemand: Boolean,
    /** The order the result sections appear in: "live", "ondemand" and "catalog". */
    val order: List<String> = SEARCH_SECTIONS
)

/** Nuvio's search sections, in their default order. */
val SEARCH_SECTIONS = listOf("live", "ondemand", "catalog")

/** A saved search order, with anything missing put back at the end (in the default order). */
fun parseSearchOrder(raw: String?): List<String> {
    val saved = raw.orEmpty().split(',').map { it.trim() }.filter { it in SEARCH_SECTIONS }.distinct()
    return saved + SEARCH_SECTIONS.filter { it !in saved }
}
