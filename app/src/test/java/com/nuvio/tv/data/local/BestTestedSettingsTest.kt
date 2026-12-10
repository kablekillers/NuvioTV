package com.nuvio.tv.data.local

import com.nuvio.tv.core.sync.shouldExcludePreferenceFromProfileSettingsSync
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class BestTestedSettingsTest {
    @Test
    fun bestTestedIsTheDefaultAndMergeIsOff() {
        assertEquals(StreamAutoPlayMode.BEST_TESTED, PlayerSettings().streamAutoPlayMode)
        assertFalse(PlayerSettings().mergeAllSources)
    }

    @Test
    fun bothRideWithThePlayerSettingsSync() {
        // Created profiles mirror Profile 1 through the player-settings sync blob.
        assertFalse(shouldExcludePreferenceFromProfileSettingsSync("player_settings", "merge_all_sources"))
        assertFalse(shouldExcludePreferenceFromProfileSettingsSync("player_settings", "stream_auto_play_mode"))
        assertFalse(shouldExcludePreferenceFromProfileSettingsSync("player_settings", "stream_auto_play_mode_chosen_v2"))
    }
}
