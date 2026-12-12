package com.nuvio.tv.core.player

import android.app.ActivityManager
import android.content.Context
import android.hardware.display.DisplayManager
import android.util.Log
import android.view.Display
import androidx.annotation.OptIn
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.mediacodec.MediaCodecUtil
import com.nuvio.tv.domain.model.Stream
import com.nuvio.tv.ui.screens.stream.LiveLinkChecker
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Max auto-play quality: 4K links buffer on low-end sticks (Fire TV Stick, Onn), mostly because
 * their Wi-Fi and memory can't keep up with 40-80 Mbps 4K files, and many are on 1080p TVs anyway.
 *
 * AUTO checks this device once (TV resolution, memory, a hardware 4K decoder) and, on a weak one,
 * auto-play prefers 1080p and skips 4K/1440p links; they stay in the list with a "may buffer" note.
 * The choice is kept per device (not synced with the profile): a Shield and a Fire Stick on the
 * same account need different answers.
 */
object AutoPlayQuality {
    enum class Choice { AUTO, P1080, P2160 }

    private const val TAG = "AutoPlayQuality"
    private const val PREFS = "auto_play_quality"
    private const val KEY = "max_quality"
    /** Devices with less memory than this are treated as low-end (Fire Stick 4K/Max, Onn 4K: 2 GB). */
    private const val WEAK_RAM_BYTES = 2_600L * 1024 * 1024

    private var prefs: android.content.SharedPreferences? = null
    private val _choice = MutableStateFlow(Choice.AUTO)
    val choice: StateFlow<Choice> = _choice.asStateFlow()

    /** Null until the device check has run. */
    @Volatile private var weakDevice: Boolean? = null
    @Volatile var deviceSummary: String = ""
        private set

    fun init(context: Context) {
        val p = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        prefs = p
        _choice.value = p.getString(KEY, null)?.let { runCatching { Choice.valueOf(it) }.getOrNull() } ?: Choice.AUTO
    }

    fun set(choice: Choice) {
        _choice.value = choice
        prefs?.edit()?.putString(KEY, choice.name)?.apply()
    }

    /** Runs the device check (a few binder calls): call off the main thread at start. */
    fun warmUp(context: Context) {
        if (weakDevice != null) return
        val app = context.applicationContext
        val maxDisplayHeight = runCatching {
            val display = (app.getSystemService(Context.DISPLAY_SERVICE) as DisplayManager).getDisplay(Display.DEFAULT_DISPLAY)
            display.supportedModes.maxOf { minOf(it.physicalWidth, it.physicalHeight) }
        }.getOrDefault(0)
        val am = app.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        val lowRam = am?.isLowRamDevice == true
        val totalRam = runCatching { ActivityManager.MemoryInfo().also { am?.getMemoryInfo(it) }.totalMem }.getOrDefault(0L)
        val hardware4k = hasHardware4kDecoder()
        val weak = lowRam ||
            (totalRam in 1 until WEAK_RAM_BYTES) ||
            (maxDisplayHeight in 1 until 2160) ||
            !hardware4k
        weakDevice = weak
        deviceSummary = "display=${maxDisplayHeight}p ram=${totalRam / (1024 * 1024)}MB lowRam=$lowRam hw4k=$hardware4k"
        Log.i(TAG, "weak=$weak $deviceSummary")
    }

    @OptIn(UnstableApi::class)
    private fun hasHardware4kDecoder(): Boolean = listOf(MimeTypes.VIDEO_H265, MimeTypes.VIDEO_H264).any { mime ->
        runCatching {
            MediaCodecUtil.getDecoderInfos(mime, false, false).any { info ->
                info.hardwareAccelerated &&
                    runCatching { info.isVideoSizeAndRateSupportedV21(3840, 2160, Format.NO_VALUE.toDouble()) }.getOrDefault(false)
            }
        }.getOrDefault(false)
    }

    /** True when this device was found to be low-end (false until the check has run). */
    fun isWeakDevice(): Boolean = weakDevice == true

    /** The sharpest picture auto-play should start on this device. */
    fun maxHeight(): Int = when (_choice.value) {
        Choice.P1080 -> 1080
        Choice.P2160 -> Int.MAX_VALUE
        Choice.AUTO -> if (isWeakDevice()) 1080 else Int.MAX_VALUE
    }

    /** A link sharper than auto-play should start here (4K/1440p on a capped device). */
    fun isOverCap(height: Int): Boolean = height > maxHeight() && height >= 1440

    private fun label(stream: Stream) = listOfNotNull(stream.name, stream.title, stream.description, stream.behaviorHints?.filename).joinToString(" ")

    fun advertisedHeight(stream: Stream): Int =
        maxOf(stream.qualityValue.takeIf { it in 240..4320 } ?: 0, LiveLinkChecker.advertisedHeight(label(stream)))

    fun isOverCap(stream: Stream): Boolean = isOverCap(advertisedHeight(stream))

    /** Shown under 4K links on a capped device. */
    fun warning(stream: Stream): String? =
        if (isOverCap(stream)) "⚠ 4K may buffer on this device. Auto-play picks 1080p (Settings → Playback)." else null
}
