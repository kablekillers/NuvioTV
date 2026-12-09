package com.nuvio.tv.core.player

import com.nuvio.tv.core.player.BestLinkPicker.Facts
import com.nuvio.tv.ui.screens.stream.VodProbe
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BestLinkPickerTest {
    private fun tested(height: Int, mbps: Double, firstByteMs: Long = 800, effective: Int = height, memory: Int = 0) =
        Facts(VodProbe(true, firstByteMs, mbps), cached = false, advertisedHeight = height, effectiveHeight = effective, memory = memory)

    private fun order(vararg links: Pair<String, Facts>): List<String> {
        val facts = links.toMap()
        return BestLinkPicker.order(links.map { it.first }) { facts.getValue(it) }
    }

    @Test
    fun testedFullHdComesFirst() {
        val result = order(
            "4k" to tested(2160, 40.0),
            "720" to tested(720, 30.0),
            "1080" to tested(1080, 12.0),
            "cached1080" to Facts(null, cached = true, advertisedHeight = 1080, effectiveHeight = 1080, memory = 0),
        )
        assertEquals(listOf("1080", "cached1080", "4k", "720"), result)
    }

    @Test
    fun neverUntestedDeadOrRecentlyFailed() {
        val result = order(
            "untested" to Facts(null, cached = false, advertisedHeight = 1080, effectiveHeight = 1080, memory = 0),
            "dead" to Facts(VodProbe(false), cached = false, advertisedHeight = 1080, effectiveHeight = 1080, memory = 0),
            "failed" to tested(1080, 20.0, memory = -1),
            "unclear" to Facts(VodProbe(null), cached = false, advertisedHeight = 1080, effectiveHeight = 1080, memory = 0),
        )
        assertTrue(result.isEmpty())
    }

    @Test
    fun tooSlowFullHdRanksBelowSmooth720() {
        // A 1080p link at 3 Mbps can only keep up with 720p here; a 720p link at 6 Mbps is smoother.
        val result = order(
            "slow1080" to tested(1080, 3.0, effective = 720),
            "smooth720" to tested(720, 6.0),
        )
        assertEquals(listOf("smooth720", "slow1080"), result)
    }

    @Test
    fun strongOnlyWhenFastAndQuickToStart() {
        assertTrue(BestLinkPicker.isStrong(tested(1080, 12.0, firstByteMs = 900)))
        assertFalse(BestLinkPicker.isStrong(tested(1080, 5.0, firstByteMs = 900)))
        assertFalse(BestLinkPicker.isStrong(tested(1080, 12.0, firstByteMs = 4_000)))
        assertFalse(BestLinkPicker.isStrong(tested(2160, 40.0, firstByteMs = 500)))
    }

    @Test
    fun capped1080DeviceNeverAutoPlays4k() {
        AutoPlayQuality.set(AutoPlayQuality.Choice.P1080)
        try {
            val result = order(
                "4k" to tested(2160, 60.0),
                "1080" to tested(1080, 6.0),
                "1440" to tested(1440, 30.0),
            )
            assertEquals(listOf("1080"), result)
        } finally {
            AutoPlayQuality.set(AutoPlayQuality.Choice.AUTO)
        }
    }
}
