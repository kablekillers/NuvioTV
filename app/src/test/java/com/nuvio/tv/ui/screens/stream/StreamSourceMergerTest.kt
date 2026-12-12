package com.nuvio.tv.ui.screens.stream

import com.nuvio.tv.domain.model.AddonStreams
import com.nuvio.tv.domain.model.Stream
import com.nuvio.tv.domain.model.StreamBehaviorHints
import com.nuvio.tv.domain.model.StreamDebridCacheState
import com.nuvio.tv.domain.model.StreamDebridCacheStatus
import org.junit.Assert.assertEquals
import org.junit.Test

class StreamSourceMergerTest {
    private fun stream(
        name: String,
        addon: String,
        hash: String? = null,
        url: String? = null,
        file: String? = null,
        size: Long? = null,
        cached: Boolean = false,
    ) = Stream(
        name = name, title = null, description = null, url = url, ytId = null, infoHash = hash, fileIdx = null,
        externalUrl = null,
        behaviorHints = StreamBehaviorHints(null, null, null, null, videoSize = size, filename = file),
        addonName = addon, addonLogo = null,
        debridCacheStatus = if (cached) StreamDebridCacheStatus("rd", "Real-Debrid", StreamDebridCacheState.CACHED) else null,
    )

    @Test
    fun duplicatesKeepTheCachedCopy() {
        val plain = stream("Movie 1080p", "Torrentio", hash = "ABC")
        val cached = stream("Movie 1080p", "AIOStreams", hash = "abc", cached = true)
        val sameFile = stream("Movie 1080p", "Plugin", url = "https://x/movie.mkv", file = "movie.mkv", size = 5_000_000_000)
        val sameFileAgain = stream("Movie 1080p", "Other", url = "https://y/movie.mkv", file = "Movie.mkv", size = 5_000_000_000)
        val merged = StreamSourceMerger.merge(listOf(plain, cached, sameFile, sameFileAgain))
        assertEquals(listOf(cached, sameFile), merged)
    }

    @Test
    fun sortsCachedThenResolutionThenSize() {
        val sd = stream("Movie 480p", "A", url = "https://a/1")
        val hdSmall = stream("Movie 1080p 2 GB", "A", url = "https://a/2")
        val hdBig = stream("Movie 1080p 8 GB", "B", url = "https://b/3")
        val uhd = stream("Movie 2160p", "B", url = "https://b/4")
        val unknown = stream("Movie", "C", url = "https://c/5")
        val cached720 = stream("Movie 720p [RD+]", "D")
        val merged = StreamSourceMerger.merge(listOf(sd, hdSmall, hdBig, uhd, unknown, cached720))
        assertEquals(listOf(cached720, uhd, hdBig, hdSmall, sd, unknown), merged)
    }

    @Test
    fun failedOrSlowGroupsAddNothing() {
        val link = stream("Movie 1080p", "Fast", url = "https://f/1")
        val merged = StreamSourceMerger.mergeGroups(
            listOf(
                AddonStreams("Fast", null, listOf(link)),
                AddonStreams("Slow", null, emptyList()),
            )
        )
        assertEquals(listOf(link), merged)
    }
}
