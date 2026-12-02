package com.nuvio.tv.ui.screens.sports

import androidx.compose.runtime.mutableStateMapOf
import com.nuvio.tv.core.network.NetworkResult
import com.nuvio.tv.domain.model.Stream
import com.nuvio.tv.domain.repository.StreamRepository
import com.nuvio.tv.ui.screens.stream.LiveLinkChecker
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Pre-tests Sports Hub links (as on Kable Killers Mobile): gets a link's streams and tests them best
 * quality first (⚡-marked first, then highest resolution), six at a time, stopping at the first that
 * really plays. Results are kept 30 seconds (the last one stays on screen between re-tests), and at
 * most four links are tested at once across the Sports Hub. Links that pass are "⚡ Working".
 */
internal object SportsLinkVerifier {
    private const val TTL_MILLIS = 30_000L
    private val lanes = Semaphore(4)
    private val results = mutableStateMapOf<String, Pair<Boolean, Long>>()

    /** Set by the Sports Hub's view model, so cards can test their own links. */
    @Volatile
    var repository: StreamRepository? = null

    private fun key(match: SportsCatalogMatch) = match.addon.baseUrl + "|" + match.contentType + "|" + match.streamId

    /** The last test said this link plays. */
    fun isWorking(match: SportsCatalogMatch): Boolean = results[key(match)]?.first == true

    /** Tested within the last 30 seconds (working or not). */
    fun tested(match: SportsCatalogMatch): Boolean =
        results[key(match)]?.let { System.currentTimeMillis() - it.second < TTL_MILLIS } ?: false

    /** Working links first; everything else keeps its order. */
    fun ordered(list: List<SportsCatalogMatch>): List<SportsCatalogMatch> = list.sortedBy { if (isWorking(it)) 0 else 1 }

    /** "⚡" in a stream's name: the add-on's own best pick (PenguPlay's "theoretical best"). */
    fun isBolt(vararg labels: String?): Boolean = labels.any { it?.contains('⚡') == true }

    /** Streams in test order: ⚡ first, then the highest resolution. */
    fun testOrder(streams: List<Stream>): List<Stream> = streams.sortedWith(
        compareByDescending<Stream> { isBolt(it.name, it.title, it.description) }
            .thenByDescending { maxOf(it.qualityValue, LiveLinkChecker.advertisedHeight(it.name, it.title, it.description)) }
    )

    /** Tests up to [max] links of [matches], in order. */
    suspend fun verify(matches: List<SportsCatalogMatch>, max: Int) {
        val repo = repository ?: return
        verify(repo, matches, max)
    }

    suspend fun verify(repository: StreamRepository, matches: List<SportsCatalogMatch>, max: Int) = coroutineScope {
        matches.distinctBy(::key).take(max).map { match ->
            async(Dispatchers.Default) {
                val k = key(match)
                val cached = results[k]
                if (cached != null && System.currentTimeMillis() - cached.second < TTL_MILLIS) return@async
                val ok = lanes.withPermit {
                    try {
                        val result = withTimeoutOrNull(10_000) {
                            repository.getStreamsFromAddon(match.addon, match.contentType, match.streamId)
                        }
                        val streams = (result as? NetworkResult.Success)?.data.orEmpty().filter { stream ->
                            stream.infoHash == null && stream.externalUrl == null && stream.ytId == null &&
                                stream.url?.startsWith("http", ignoreCase = true) == true
                        }
                        streams.isNotEmpty() && LiveLinkChecker.firstWorking(
                            "hub:$k", testOrder(streams), { it.url.orEmpty() },
                            { it.behaviorHints?.proxyHeaders?.request.orEmpty() },
                        ).working != null
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        false
                    }
                }
                withContext(Dispatchers.Main) { results[k] = ok to System.currentTimeMillis() }
            }
        }.awaitAll()
        Unit
    }
}
