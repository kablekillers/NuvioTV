package com.nuvio.tv.core.scout

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.emptyPreferences
import com.nuvio.tv.core.tmdb.TmdbService
import com.nuvio.tv.data.local.ProfileDataStoreFactory
import com.nuvio.tv.data.local.profileDataStoreFileName
import com.nuvio.tv.domain.model.WatchedItem
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Kable Killers picks are strictly per profile: a watch or a rating on one profile never changes
 * another profile's picks or ratings.
 */
class KkPicksProfileIsolationTest {

    private class MemoryStore : DataStore<Preferences> {
        private val mutex = Mutex()
        private val state = MutableStateFlow(emptyPreferences())
        override val data: Flow<Preferences> = state
        override suspend fun updateData(transform: suspend (t: Preferences) -> Preferences): Preferences =
            mutex.withLock { transform(state.value).also { state.value = it } }
    }

    private val stores = HashMap<String, MemoryStore>()
    private val factory = mockk<ProfileDataStoreFactory>().also { f ->
        every { f.get(any(), any()) } answers {
            stores.getOrPut(profileDataStoreFileName(firstArg(), secondArg())) { MemoryStore() }
        }
    }
    private val tmdb = mockk<TmdbService>().also { t ->
        every { t.apiKey() } returns "key"
        every { t.cachedTmdbId(any()) } returns null
    }
    private val builder = mockk<ScoutPicksBuilder>().also { b ->
        // One pick per watched title: "like <title>", so the picks show whose history built them.
        coEvery { b.build(any(), any(), any(), any(), any(), any()) } answers {
            firstArg<List<WatchedItem>>().mapIndexed { i, w -> ScoutPick(1000 + i, false, "like ${w.title}", w.title) }
        }
        coEvery { b.buildGeneral(any(), any()) } returns listOf(ScoutPick(1, false, "Popular film", ""))
    }
    private val repository = ScoutPicksRepository(factory, builder, tmdb)

    // The profile's own picks ("like <title>"): a thin side is topped up with general picks.
    private suspend fun own(profile: Int) = repository.cached(profile).first().map { it.name }.filter { it.startsWith("like ") }

    private fun watched(title: String) = WatchedItem(contentId = "tt${title.hashCode().toUInt()}", contentType = "movie", title = title, watchedAt = 1_000L)

    @Test
    fun `each profile has its own store file`() {
        assertEquals("scout", profileDataStoreFileName(1, ScoutPicksRepository.FEATURE))
        assertNotEquals(profileDataStoreFileName(1, ScoutPicksRepository.FEATURE), profileDataStoreFileName(2, ScoutPicksRepository.FEATURE))
        assertNotEquals(profileDataStoreFileName(2, ScoutPicksRepository.FEATURE), profileDataStoreFileName(3, ScoutPicksRepository.FEATURE))
    }

    @Test
    fun `a watch on profile A doesn't change profile B's picks`() = runTest {
        repository.refreshIfDue(1, listOf(watched("Alien")), emptyList(), "en", now = 10_000L)
        repository.refreshIfDue(2, listOf(watched("Frozen")), emptyList(), "en", now = 10_000L)

        assertEquals(listOf("like Alien"), own(1))
        assertEquals(listOf("like Frozen"), own(2))

        // Profile A watches more; B's picks stay its own.
        repository.refreshIfDue(1, listOf(watched("Alien"), watched("Aliens")), emptyList(), "en", now = 10_000L + SCOUT_REFRESH_MS + 1)
        assertEquals(listOf("like Frozen"), own(2))
    }

    @Test
    fun `a rating on profile A doesn't reach profile B`() = runTest {
        repository.refreshIfDue(1, listOf(watched("Alien")), emptyList(), "en", now = 10_000L)
        repository.refreshIfDue(2, listOf(watched("Alien")), emptyList(), "en", now = 10_000L)

        // A says Not for me to the pick: gone from A only.
        assertTrue(repository.setRating(1, "tmdb:1000", false, "like Alien", ScoutRating.NOT_FOR_ME, tmdbId = 1000))
        assertTrue(own(1).isEmpty())
        assertEquals(listOf("like Alien"), own(2))
        assertTrue(repository.ratings(2).first().isEmpty())
        assertEquals(1, repository.ratings(1).first().size)
    }

    @Test
    fun `a brand-new profile gets general picks, not another profile's`() = runTest {
        repository.refreshIfDue(1, listOf(watched("Alien")), emptyList(), "en", now = 10_000L)
        repository.refreshIfDue(3, emptyList(), emptyList(), "en", now = 10_000L)
        assertEquals(listOf("Popular film"), repository.cached(3).first().map { it.name })

        // Its first watch replaces the general picks at once, with its own.
        repository.refreshIfDue(3, listOf(watched("Moana")), emptyList(), "en", now = 20_000L)
        assertEquals(listOf("like Moana"), own(3))
    }
}
