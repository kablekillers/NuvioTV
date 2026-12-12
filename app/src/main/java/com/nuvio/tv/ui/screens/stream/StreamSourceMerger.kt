package com.nuvio.tv.ui.screens.stream

import com.nuvio.tv.domain.model.AddonStreams
import com.nuvio.tv.domain.model.Stream
import com.nuvio.tv.domain.model.StreamDebridCacheState

/**
 * "Merge all sources" (same as Kable Killers Mobile): every add-on's and plugin's links for a
 * movie / episode in one list.
 *
 * Duplicates (same torrent hash, or same file name + size) are dropped, keeping the better copy
 * (cached / debrid first, then one that plays straight from a URL). Order: cached / debrid /
 * instant first, then picture size (4K, 1440p, 1080p, 720p, SD, then links that don't say), then
 * file size (largest first). Links that tie keep the order the add-ons gave them.
 */
internal object StreamSourceMerger {

    /** Every group's links merged into one list; failed or slow groups just add nothing yet. */
    fun mergeGroups(groups: List<AddonStreams>): List<Stream> = merge(groups.flatMap { it.streams })

    fun merge(streams: List<Stream>): List<Stream> {
        val kept = ArrayList<Stream>(streams.size)
        val byKey = HashMap<String, Int>()
        streams.forEach { stream ->
            val keys = dedupKeys(stream)
            val existing = keys.firstNotNullOfOrNull { byKey[it] }
            if (existing == null) {
                kept += stream
                keys.forEach { byKey[it] = kept.lastIndex }
            } else {
                if (betterCopy(stream, kept[existing])) kept[existing] = stream
                keys.forEach { byKey.putIfAbsent(it, existing) }
            }
        }
        return kept.withIndex()
            .sortedWith(
                compareByDescending<IndexedValue<Stream>> { if (isInstant(it.value)) 1 else 0 }
                    .thenByDescending { resolutionTier(it.value) }
                    .thenByDescending { sizeBytes(it.value) ?: -1L }
                    .thenBy { it.index },
            )
            .map { it.value }
    }

    /** The small "where it came from" label: the add-on or plugin (and AIOStreams' inner source). */
    fun sourceLabel(stream: Stream): String {
        val addon = stream.addonName.trim()
        val inner = stream.clientResolve?.stream?.raw?.indexer?.trim()
            ?.takeIf { it.isNotEmpty() && !it.equals(addon, ignoreCase = true) }
        return if (inner != null) "$addon · $inner" else addon
    }

    internal fun dedupKeys(stream: Stream): List<String> = buildList {
        stream.getEffectiveInfoHash()?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }?.let { add("hash:$it") }
        val name = fileName(stream)?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }
        val size = sizeBytes(stream)
        if (name != null && size != null && size > 0) add("file:$name|$size")
    }

    private fun betterCopy(candidate: Stream, current: Stream): Boolean {
        val c = isInstant(candidate)
        val k = isInstant(current)
        if (c != k) return c
        // Same tier: a link that plays straight away beats one that still has to be resolved.
        val cDirect = candidate.getStreamUrl() != null
        val kDirect = current.getStreamUrl() != null
        return cDirect && !kDirect
    }

    private val instantMark = Regex("""\+\]|\[\w+\+|⚡|\bcached\b|\binstant\b""", RegexOption.IGNORE_CASE)

    internal fun isInstant(stream: Stream): Boolean =
        stream.debridCacheStatus?.state == StreamDebridCacheState.CACHED ||
            stream.isDirectDebrid() ||
            instantMark.containsMatchIn(label(stream))

    /** 5 = 4K, 4 = 1440p, 3 = 1080p, 2 = 720p, 1 = SD, 0 = doesn't say. */
    internal fun resolutionTier(stream: Stream): Int {
        val height = listOfNotNull(stream.clientResolve?.stream?.raw?.parsed?.resolution, label(stream), fileName(stream))
            .firstNotNullOfOrNull { text -> LiveLinkChecker.advertisedHeight(text).takeIf { it > 0 } }
            ?: stream.qualityValue.takeIf { it in 240..4320 } ?: 0
        return when {
            height >= 2160 -> 5
            height >= 1440 -> 4
            height >= 1080 -> 3
            height >= 720 -> 2
            height > 0 -> 1
            else -> 0
        }
    }

    internal fun sizeBytes(stream: Stream): Long? =
        stream.behaviorHints?.videoSize?.takeIf { it > 0 }
            ?: stream.clientResolve?.stream?.raw?.size?.takeIf { it > 0 }
            ?: stream.debridCacheStatus?.cachedSize?.takeIf { it > 0 }
            ?: sizeInText(label(stream))

    private val sizeText = Regex("""(\d+(?:[.,]\d+)?)\s*(TB|TiB|GB|GiB|MB|MiB)\b""", RegexOption.IGNORE_CASE)

    private fun sizeInText(text: String): Long? {
        val m = sizeText.find(text) ?: return null
        val n = m.groupValues[1].replace(',', '.').toDoubleOrNull() ?: return null
        val unit = when (m.groupValues[2].lowercase()) {
            "tb", "tib" -> 1024.0 * 1024 * 1024 * 1024
            "gb", "gib" -> 1024.0 * 1024 * 1024
            else -> 1024.0 * 1024
        }
        return (n * unit).toLong().takeIf { it > 0 }
    }

    private fun fileName(stream: Stream): String? =
        stream.behaviorHints?.filename?.takeIf { it.isNotBlank() }
            ?: stream.clientResolve?.filename?.takeIf { it.isNotBlank() }
            ?: stream.clientResolve?.stream?.raw?.filename?.takeIf { it.isNotBlank() }
            ?: stream.debridCacheStatus?.cachedName?.takeIf { it.isNotBlank() }

    private fun label(stream: Stream) = listOfNotNull(stream.name, stream.title, stream.description).joinToString(" ")
}
