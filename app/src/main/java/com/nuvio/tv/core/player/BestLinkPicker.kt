package com.nuvio.tv.core.player

import com.nuvio.tv.core.links.LinkMemory
import com.nuvio.tv.domain.model.Stream
import com.nuvio.tv.ui.screens.stream.LiveLinkChecker
import com.nuvio.tv.ui.screens.stream.VodLinkChecker
import com.nuvio.tv.ui.screens.stream.VodProbe

/**
 * "Best tested link" auto-play (same as Kable Killers Mobile): start a link like a streaming app
 * would, but only one that has proven it works.
 *
 * A link can only be auto-played if it passed the background test (sent video, with its speed
 * measured) or the debrid service reports it cached. Untested, failed and recently failed links
 * are never auto-played. Among the good ones:
 *  5. tested 1080p links fast enough for 1080p
 *  4. cached 1080p links (not tested)
 *  3. tested 4K / 1440p links fast enough to play at least 1080p here
 *  2. tested or cached 720p+ links that can keep up with 720p
 *  1. tested links that don't say their quality
 * Within each: links that played before first, then the fastest, then the quickest to start.
 */
internal object BestLinkPicker {
    /** Speed a tested 1080p link needs before it starts without waiting for the other tests. */
    const val STRONG_MBPS = 8.0
    const val STRONG_FIRST_BYTE_MS = 2_500L

    data class Facts(
        val probe: VodProbe?,
        val cached: Boolean,
        val advertisedHeight: Int,
        /** What the link can really play here (its speed and the connection), see VodLinkChecker. */
        val effectiveHeight: Int,
        /** LinkMemory: >0 played before, <0 failed recently. */
        val memory: Int,
    ) {
        val verified: Boolean get() = probe?.working == true
    }

    fun tier(f: Facts): Int {
        if (f.memory < 0 || f.probe?.working == false) return 0
        // Max auto-play quality: 4K/1440p links aren't auto-played on low-end devices (they buffer).
        if (AutoPlayQuality.isOverCap(f.advertisedHeight)) return 0
        val fullHd = f.advertisedHeight in 1080 until 1440
        return when {
            f.verified && fullHd && f.effectiveHeight >= 1080 -> 5
            f.cached && fullHd && !f.verified -> 4
            f.verified && f.advertisedHeight >= 1440 && f.effectiveHeight >= 1080 -> 3
            (f.verified || f.cached) && f.advertisedHeight >= 720 && f.effectiveHeight >= 720 -> 2
            f.verified && f.advertisedHeight == 0 -> 1
            else -> 0
        }
    }

    /** A link so clearly right that there's no need to wait for the rest of the tests. */
    fun isStrong(f: Facts): Boolean =
        tier(f) == 5 && (f.probe?.mbps ?: 0.0) >= STRONG_MBPS &&
            (f.probe?.firstByteMs ?: Long.MAX_VALUE) in 1..STRONG_FIRST_BYTE_MS

    /** The links that may be auto-played, best first. Empty: show the list instead. */
    fun <T> order(streams: List<T>, facts: (T) -> Facts): List<T> =
        streams.map { it to facts(it) }
            .filter { tier(it.second) > 0 }
            .sortedWith(
                compareByDescending<Pair<T, Facts>> { tier(it.second) }
                    .thenByDescending { it.second.memory }
                    .thenByDescending { it.second.probe?.mbps ?: if (it.second.cached) 50.0 else 0.0 }
                    .thenBy { it.second.probe?.firstByteMs ?: Long.MAX_VALUE },
            )
            .map { it.first }

    /** The title being picked for (its id and name), for "remember what works". */
    @Volatile var viewing: Pair<String?, String?>? = null

    private fun label(stream: Stream) = listOfNotNull(stream.name, stream.title, stream.description).joinToString(" ")

    /** Facts from the live link tests and link memory. */
    fun liveFacts(stream: Stream): Facts {
        val memory = viewing?.let { (id, title) ->
            LinkMemory.score(id, title, stream.addonName, stream.name ?: stream.addonName)
        } ?: 0
        val probe = VodLinkChecker.probe(stream)
        val advertised = maxOf(stream.qualityValue.takeIf { it in 240..4320 } ?: 0, LiveLinkChecker.advertisedHeight(label(stream)))
        return Facts(
            probe = probe,
            cached = VodLinkChecker.isCached(stream),
            advertisedHeight = advertised,
            effectiveHeight = if (probe?.working == true && advertised > 0) VodLinkChecker.effectiveHeight(stream, advertised) else advertised,
            memory = memory,
        )
    }

    fun order(streams: List<Stream>): List<Stream> = order(streams, ::liveFacts)

    fun isStrong(stream: Stream): Boolean = isStrong(liveFacts(stream))
}
