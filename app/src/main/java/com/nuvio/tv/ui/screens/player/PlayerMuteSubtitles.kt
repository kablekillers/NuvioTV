package com.nuvio.tv.ui.screens.player

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioManager
import android.os.Build
import kotlinx.coroutines.flow.update

/**
 * Subtitles when muted (like Kable Killers Mobile): turning the volume all the way down or muting
 * turns subtitles on (English first, else the first track; built-in tracks before add-on ones), and
 * turning it back up turns off the ones this switched on. A choice made by hand is left alone.
 *
 * Only sees the TV box's own volume: on remotes that change the TV's volume over HDMI-CEC, the box
 * never hears about it.
 */
internal fun PlayerRuntimeController.startMuteSubtitleWatch() {
    if (muteSubtitleReceiver != null) return
    val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) = onDeviceVolumeChanged()
    }
    val filter = IntentFilter().apply {
        addAction("android.media.VOLUME_CHANGED_ACTION")
        addAction("android.media.STREAM_MUTE_CHANGED_ACTION")
    }
    runCatching {
        if (Build.VERSION.SDK_INT >= 33) {
            context.registerReceiver(receiver, filter, Context.RECEIVER_EXPORTED)
        } else {
            @Suppress("UnspecifiedRegisterReceiverFlag")
            context.registerReceiver(receiver, filter)
        }
        muteSubtitleReceiver = receiver
    }
}

internal fun PlayerRuntimeController.stopMuteSubtitleWatch() {
    val receiver = muteSubtitleReceiver ?: return
    muteSubtitleReceiver = null
    runCatching { context.unregisterReceiver(receiver) }
}

private fun PlayerRuntimeController.isDeviceMuted(): Boolean {
    val audio = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return false
    val volume = runCatching { audio.getStreamVolume(AudioManager.STREAM_MUSIC) }.getOrDefault(1)
    val muted = runCatching { audio.isStreamMute(AudioManager.STREAM_MUSIC) }.getOrDefault(false)
    return volume == 0 || muted
}

internal fun PlayerRuntimeController.onDeviceVolumeChanged() {
    val muted = isDeviceMuted()
    val state = _uiState.value
    if (muted) {
        if (!subtitlesWhenMutedSetting || subtitlesTurnedOnForMute) return
        if (state.selectedSubtitleTrackIndex >= 0 || state.selectedAddonSubtitle != null) return
        fun english(lang: String?) = lang?.lowercase()?.let { it.startsWith("en") || it == "eng" } == true
        val tracks = state.subtitleTracks.filterNot { it.isForced }
        val track = tracks.firstOrNull { english(it.language) } ?: tracks.firstOrNull()
        if (track != null) {
            selectSubtitleTrack(track.index)
            _uiState.update { it.copy(selectedSubtitleTrackIndex = track.index, selectedAddonSubtitle = null) }
            subtitlesTurnedOnForMute = true
            return
        }
        val addon = state.addonSubtitles.firstOrNull { english(it.lang) } ?: state.addonSubtitles.firstOrNull() ?: return
        selectAddonSubtitle(addon)
        _uiState.update { it.copy(selectedAddonSubtitle = addon) }
        subtitlesTurnedOnForMute = true
    } else if (subtitlesTurnedOnForMute) {
        subtitlesTurnedOnForMute = false
        disableSubtitles()
        _uiState.update { it.copy(selectedSubtitleTrackIndex = -1, selectedAddonSubtitle = null) }
    }
}
