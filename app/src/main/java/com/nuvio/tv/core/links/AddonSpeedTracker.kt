package com.nuvio.tv.core.links

import android.content.Context
import android.content.SharedPreferences

/**
 * Remembers on this TV how fast each add-on answers link requests and whether it keeps failing.
 * Add-ons that are often slow or broken get less time to answer (so the list stops waiting on
 * them) and are listed after the add-ons that work.
 */
object AddonSpeedTracker {
    /** Time any add-on gets to answer. */
    private const val NORMAL_TIMEOUT_MS = 25_000L
    /** Time an add-on that's often slow or broken gets. */
    private const val SHORT_TIMEOUT_MS = 9_000L
    private const val SLOW_MS = 12_000L
    private const val FAILS_TO_DEMOTE = 3

    @Volatile private var prefs: SharedPreferences? = null

    private fun prefs(context: Context): SharedPreferences =
        prefs ?: context.applicationContext.getSharedPreferences("addon_speed", Context.MODE_PRIVATE).also { prefs = it }

    private fun id(key: String) = key.trimEnd('/').lowercase().hashCode().toString()

    /** True when the add-on has failed several times in a row, or usually takes a long time. */
    fun isUnreliable(context: Context, addonKey: String): Boolean {
        val p = prefs(context)
        val k = id(addonKey)
        return p.getInt("${k}_fails", 0) >= FAILS_TO_DEMOTE || p.getLong("${k}_avg", 0L) >= SLOW_MS
    }

    fun timeoutFor(context: Context, addonKey: String): Long =
        if (isUnreliable(context, addonKey)) SHORT_TIMEOUT_MS else NORMAL_TIMEOUT_MS

    /** Records one answer: [ok] false for errors and timeouts. */
    fun record(context: Context, addonKey: String, elapsedMs: Long, ok: Boolean) {
        val p = prefs(context)
        val k = id(addonKey)
        val avg = p.getLong("${k}_avg", 0L)
        val newAvg = if (avg == 0L) elapsedMs else (avg * 2 + elapsedMs) / 3
        p.edit()
            .putLong("${k}_avg", newAvg)
            .putInt("${k}_fails", if (ok) 0 else p.getInt("${k}_fails", 0) + 1)
            .apply()
    }

    /** The add-ons in their order, with the slow or broken ones moved to the end. */
    fun <T> sinkUnreliable(context: Context, items: List<T>, key: (T) -> String): List<T> {
        val (bad, good) = items.partition { isUnreliable(context, key(it)) }
        return good + bad
    }
}
