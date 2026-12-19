package com.nuvio.tv.core.scout

import com.nuvio.tv.domain.model.WatchProgress
import com.nuvio.tv.domain.model.WatchedItem

/**
 * The Kable Killers picks page's watch-stats strip, worked out like Kable Killers Mobile's
 * (features/curio/CurioWatchStats.kt) from the active profile's own history only.
 * Watch time is how far each film or episode was played (a rewatch counts once).
 */
data class KkWatchStats(
    val hoursWatched: Int,
    val filmsWatched: Int,
    val showsWatched: Int,
    val episodesWatched: Int,
    val xp: Long,
    val level: Int,
    val levelTitle: String,
    /** 0..1 through the current level. */
    val levelProgress: Float,
)

internal object KkLevels {
    const val XP_PER_MINUTE = 1L
    const val XP_PER_FINISHED_TITLE = 25L

    /** Total XP to reach [level]: level 1 needs none, each level costs more than the last. */
    fun xpToReach(level: Int): Long = if (level <= 1) 0L else 100L * (level - 1) * level

    fun levelFor(xp: Long): Int {
        var level = 1
        while (xpToReach(level + 1) <= xp && level < 999) level++
        return level
    }

    private val titles = listOf(
        1 to "New viewer", 3 to "Couch regular", 5 to "Movie fan", 10 to "Binge watcher",
        15 to "Screen buff", 20 to "Cinephile", 30 to "Critic", 40 to "Kable Killer", 50 to "Legend",
    )

    fun titleFor(level: Int): String = titles.last { level >= it.first }.second
}

fun kkWatchStats(watched: List<WatchedItem>, progress: List<WatchProgress>): KkWatchStats {
    // One entry per film / episode, the furthest it was played.
    val played = progress.filter { it.contentId.isNotBlank() }
        .groupBy { Triple(it.contentId, it.season, it.episode) }
        .values.sumOf { rows -> rows.maxOf { row -> if (row.duration > 0) minOf(row.position, row.duration) else row.position }.coerceAtLeast(0L) }
    val finished = watched.filter { it.contentId.isNotBlank() }
    val films = finished.filter { !it.contentType.isTv() }.distinctBy { it.contentId }.size
    val episodes = finished.filter { it.contentType.isTv() && it.episode != null }
        .distinctBy { Triple(it.contentId, it.season, it.episode) }.size
    val shows = finished.filter { it.contentType.isTv() }.distinctBy { it.contentId }.size
    val minutes = played / 60_000L
    val xp = minutes * KkLevels.XP_PER_MINUTE + (films + episodes).toLong() * KkLevels.XP_PER_FINISHED_TITLE
    val level = KkLevels.levelFor(xp)
    val floor = KkLevels.xpToReach(level)
    val next = KkLevels.xpToReach(level + 1)
    return KkWatchStats(
        hoursWatched = (minutes / 60).toInt(),
        filmsWatched = films,
        showsWatched = shows,
        episodesWatched = episodes,
        xp = xp,
        level = level,
        levelTitle = KkLevels.titleFor(level),
        levelProgress = if (next <= floor) 0f else ((xp - floor).toFloat() / (next - floor)).coerceIn(0f, 1f),
    )
}
