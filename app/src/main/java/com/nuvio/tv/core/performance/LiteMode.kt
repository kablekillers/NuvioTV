package com.nuvio.tv.core.performance

import android.content.Context
import com.nuvio.tv.core.profile.ProfileManager
import com.nuvio.tv.data.local.LayoutPreferenceDataStore
import com.nuvio.tv.data.local.TrailerSettingsDataStore
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Lite mode for older Fire Sticks: one switch that turns off background trailers, moving and
 * expanding backdrops, the big full-screen hero backdrop, sidebar blur, card depth effects, the
 * start-up splash, smooth focus scrolling and the trailer that plays in a focused card, and turns on fast left/right
 * navigation. Turning it off puts every one of those back the way it was.
 * Per profile, like the settings it changes.
 */
@Singleton
class LiteModeController @Inject constructor(
    @ApplicationContext private val context: Context,
    private val profileManager: ProfileManager,
    private val layout: LayoutPreferenceDataStore,
    private val trailers: TrailerSettingsDataStore,
) {
    private val prefs = context.getSharedPreferences("lite_mode", Context.MODE_PRIVATE)
    private val _enabled = MutableStateFlow(isOn())
    val enabled: StateFlow<Boolean> = _enabled.asStateFlow()

    private fun profileKey() = "p" + profileManager.activeProfileId.value

    fun isOn(): Boolean = prefs.getBoolean(profileKey() + "_on", false)

    private fun cardPreviewOn(): Boolean {
        com.nuvio.tv.ui.components.trailerpreview.TrailerPreviewSettings.load(context)
        return com.nuvio.tv.ui.components.trailerpreview.TrailerPreviewSettings.enabled.value
    }

    /** Re-reads the switch for the profile now in use. */
    fun refresh() { _enabled.value = isOn() }

    suspend fun setEnabled(on: Boolean) {
        if (on == isOn()) { refresh(); return }
        val p = profileKey()
        if (on) {
            // Remember how things were, so turning Lite mode off restores them.
            prefs.edit()
                .putBoolean("${p}_trailers", trailers.settings.first().enabled)
                .putBoolean("${p}_expand", layout.focusedPosterBackdropExpandEnabled.first())
                .putBoolean("${p}_backdropTrailer", layout.focusedPosterBackdropTrailerEnabled.first())
                .putBoolean("${p}_heroBackdrop", layout.modernHeroFullScreenBackdropEnabled.first())
                .putBoolean("${p}_sidebarBlur", layout.modernSidebarBlurEnabled.first())
                .putBoolean("${p}_cardDepth", layout.cardDepthStyle.first().enabled)
                .putBoolean("${p}_splash", layout.startupSplashEnabled.first())
                .putBoolean("${p}_smoothScroll", layout.smoothBringIntoViewEnabled.first())
                .putBoolean("${p}_fastNav", layout.fastHorizontalNavigationEnabled.first())
                .putBoolean("${p}_cardPreview", cardPreviewOn())
                .putBoolean("${p}_on", true)
                .commit()
            trailers.setEnabled(false)
            layout.setFocusedPosterBackdropExpandEnabled(false)
            layout.setFocusedPosterBackdropTrailerEnabled(false)
            layout.setModernHeroFullScreenBackdropEnabled(false)
            layout.setModernSidebarBlurEnabled(false)
            layout.setCardDepthEnabled(false)
            layout.setStartupSplashEnabled(false)
            layout.setSmoothBringIntoViewEnabled(false)
            layout.setFastHorizontalNavigationEnabled(true)
            com.nuvio.tv.ui.components.trailerpreview.TrailerPreviewSettings.setEnabled(context, false)
        } else {
            trailers.setEnabled(prefs.getBoolean("${p}_trailers", true))
            layout.setFocusedPosterBackdropExpandEnabled(prefs.getBoolean("${p}_expand", true))
            layout.setFocusedPosterBackdropTrailerEnabled(prefs.getBoolean("${p}_backdropTrailer", false))
            layout.setModernHeroFullScreenBackdropEnabled(prefs.getBoolean("${p}_heroBackdrop", false))
            layout.setModernSidebarBlurEnabled(prefs.getBoolean("${p}_sidebarBlur", false))
            layout.setCardDepthEnabled(prefs.getBoolean("${p}_cardDepth", false))
            layout.setStartupSplashEnabled(prefs.getBoolean("${p}_splash", true))
            layout.setSmoothBringIntoViewEnabled(prefs.getBoolean("${p}_smoothScroll", true))
            layout.setFastHorizontalNavigationEnabled(prefs.getBoolean("${p}_fastNav", false))
            if (prefs.contains("${p}_cardPreview")) {
                com.nuvio.tv.ui.components.trailerpreview.TrailerPreviewSettings.setEnabled(context, prefs.getBoolean("${p}_cardPreview", true))
            }
            prefs.edit().putBoolean("${p}_on", false).commit()
        }
        refresh()
    }
}
