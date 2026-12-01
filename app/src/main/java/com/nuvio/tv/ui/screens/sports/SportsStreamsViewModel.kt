package com.nuvio.tv.ui.screens.sports

import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class SportsStreamsViewModel @Inject constructor(
    private val discovery: SportsAddonDiscovery,
    private val liveTv: SportsLiveTv,
    private val hubSearch: SportsHubSearch,
    private val liveTvRepositoryLazy: dagger.Lazy<com.nuvio.tv.livetv.data.LiveTvRepository>,
    private val streamRepository: com.nuvio.tv.domain.repository.StreamRepository,
) : ViewModel() {
    // Built only when US Channels is opened (not for every Sports Hub visit).
    private val liveTvRepository get() = liveTvRepositoryLazy.get()

    /** Live TV channels and guide listings, for "On now" in US Channels. */
    val liveChannels by lazy { liveTvRepository.channels }
    val guidePrograms by lazy { liveTvRepository.programs }

    /** What's on now for each US channel name (from the Live TV guide), by channel name. */
    fun nowOn(
        names: List<String>,
        channels: List<com.nuvio.tv.livetv.model.LiveChannel>,
        programs: Map<String, List<com.nuvio.tv.livetv.model.EpgProgram>>,
        nowMs: Long,
    ): Map<String, String> {
        if (names.isEmpty() || channels.isEmpty()) return emptyMap()
        val byKey = HashMap<String, com.nuvio.tv.livetv.model.LiveChannel>()
        channels.forEach { ch -> com.nuvio.tv.core.links.LinkMemory.channelKey(ch.name)?.let { byKey.putIfAbsent(it, ch) } }
        val out = HashMap<String, String>()
        val missing = ArrayList<String>()
        names.forEach { name ->
            val ch = com.nuvio.tv.core.links.LinkMemory.channelKey(name)?.let { byKey[it] } ?: return@forEach
            val list = programs[ch.key]
            if (list == null) missing += ch.key
            else list.firstOrNull { it.startMs <= nowMs && nowMs < it.stopMs }?.let { out[name] = it.title }
        }
        if (missing.isNotEmpty()) liveTvRepository.loadChannelsNow(missing)
        return out
    }

    var matches by androidx.compose.runtime.mutableStateOf<List<SportsCatalogMatch>>(emptyList())
        private set
    var browse by androidx.compose.runtime.mutableStateOf<List<SportsCatalogMatch>>(emptyList())
        private set
    var diagnostics by androidx.compose.runtime.mutableStateOf("")
        private set
    var loading by androidx.compose.runtime.mutableStateOf(false)
        private set
    var error by androidx.compose.runtime.mutableStateOf<String?>(null)
        private set
    /** Add-ons searched so far for this game (done, total); null when not searching. */
    var progress by androidx.compose.runtime.mutableStateOf<Pair<Int, Int>?>(null)
        private set
    /** Links that were checked and play (⚡ Working). */
    var working by androidx.compose.runtime.mutableStateOf<Set<String>>(emptySet())
        private set
    private var job: Job? = null
    private var verifyJob: Job? = null

    /** The key [working] uses for a link. */
    fun keyOf(match: SportsCatalogMatch): String = match.addon.baseUrl + "|" + match.contentType + "|" + match.streamId

    /** Both teams' names in the title: a real game link, not a channel or a guess. */
    private fun namesTeams(match: SportsCatalogMatch) = match.score >= 50

    /** Checked-and-working links that name both teams go to the top; the rest keep their order. */
    private fun prioritized(list: List<SportsCatalogMatch>): List<SportsCatalogMatch> {
        val ok = working
        val (top, rest) = list.partition { namesTeams(it) && keyOf(it) in ok }
        return top + rest
    }

    /**
     * Checks the game links that name both teams (up to 12): gets each one's streams and tests them
     * highest quality first, six at a time, until one plays. Those links get ⚡ Working and move up.
     */
    private fun verify(eventId: String, list: List<SportsCatalogMatch>) {
        verifyJob?.cancel()
        val candidates = list.filter(::namesTeams).filter { keyOf(it) !in working }.take(12)
        if (candidates.isEmpty()) return
        verifyJob = viewModelScope.launch {
            candidates.chunked(6).forEach { batch ->
                val found = batch.map { match ->
                    async {
                        val result = kotlinx.coroutines.withTimeoutOrNull(10_000) {
                            runCatching { streamRepository.getStreamsFromAddon(match.addon, match.contentType, match.streamId) }.getOrNull()
                        }
                        val streams = (result as? com.nuvio.tv.core.network.NetworkResult.Success)?.data.orEmpty()
                            .filter { it.infoHash == null && it.externalUrl == null && it.url?.startsWith("http", ignoreCase = true) == true }
                            .sortedByDescending { maxOf(it.qualityValue, com.nuvio.tv.ui.screens.stream.LiveLinkChecker.advertisedHeight(it.name, it.title, it.description)) }
                        val check = com.nuvio.tv.ui.screens.stream.LiveLinkChecker.firstWorking(
                            "hub:" + keyOf(match), streams, { it.url.orEmpty() },
                            { it.behaviorHints?.proxyHeaders?.request.orEmpty() }
                        )
                        match.takeIf { check.working != null }
                    }
                }.awaitAll().filterNotNull()
                if (loadedEventId != eventId) return@launch
                if (found.isNotEmpty()) {
                    working = working + found.map(::keyOf)
                    matches = prioritized(matches)
                }
            }
        }
    }
    private var loadedEventId: String? = null

    suspend fun browseLeague(league: SportsLeague, events: List<SportsEvent>, replays: Boolean): List<SportsCatalogMatch> =
        discovery.discoverLeague(league, events, replays)

    suspend fun findNflChannels(): List<SportsCatalogMatch> = discovery.findNflChannels()

    fun cachedNflChannels(): List<SportsCatalogMatch>? = discovery.cachedNflChannels()

    fun cachedUsChannels(): List<SportsTvChannel>? = liveTv.peekChannels()
    suspend fun usChannels(): List<SportsTvChannel> = liveTv.usChannels()
    fun cachedLiveEvents(): List<SportsLiveEvent>? = liveTv.peekEvents()
    suspend fun liveEvents(): List<SportsLiveEvent> = liveTv.liveEvents()
    suspend fun searchAddons(query: String): List<SportsCatalogMatch> = hubSearch.addons(query)

    fun lookup(event: SportsEvent) {
        // Coming back from the stream picker re-opens the same game: keep what we found.
        if (event.id == loadedEventId && error == null) return
        loadedEventId = event.id
        job?.cancel()
        verifyJob?.cancel()
        matches = emptyList()
        browse = emptyList()
        diagnostics = ""
        error = null
        progress = null
        loading = true
        job = viewModelScope.launch {
            try {
                val isFinal = event.status == SportsEventStatus.FINAL || event.kind == SportsContentKind.REPLAY
                // Links appear as each add-on answers instead of after the slowest one.
                val showPartial: (List<SportsCatalogMatch>) -> Unit = { partial ->
                    viewModelScope.launch { if (loading && partial.size >= matches.size) matches = prioritized(partial) }
                }
                val showProgress: (Int, Int) -> Unit = { done, total ->
                    viewModelScope.launch { if (loading) progress = done to total }
                }
                val result = if (isFinal) {
                    coroutineScope {
                        val recordings = async { discovery.discover(event, replays = true, onPartial = showPartial, onProgress = showProgress) }
                        val live = async { discovery.discover(event) }
                        recordings.await().takeIf { it.matches.isNotEmpty() } ?: live.await()
                    }
                } else {
                    discovery.discover(event, onPartial = showPartial, onProgress = showProgress)
                }
                matches = prioritized(result.matches)
                verify(event.id, matches)
                browse = result.browse
                diagnostics = "Checked ${result.catalogsChecked} catalogs • ${result.catalogItems} entries • ${result.catalogErrors} errors"
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: Exception) {
                error = "Could not load sports sources. Please try again."
            } finally {
                loading = false
                progress = null
            }
        }
    }

    private var prefetchJob: Job? = null

    /** Looks up links for live games in the background (cached), a few at a time. */
    fun prefetchLive(events: List<SportsEvent>) {
        prefetchJob?.cancel()
        if (events.isEmpty()) return
        prefetchJob = viewModelScope.launch {
            kotlinx.coroutines.delay(3_000)
            events.take(4).forEach { event ->
                runCatching { discovery.discover(event) }
                    .onFailure { if (it is CancellationException) throw it }
            }
        }
    }

    fun clear() {
        job?.cancel()
        verifyJob?.cancel()
        progress = null
        loadedEventId = null
        matches = emptyList()
        browse = emptyList()
        diagnostics = ""
        loading = false
        error = null
    }
}
