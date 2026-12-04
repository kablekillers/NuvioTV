package com.nuvio.tv.core.player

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

/**
 * Compatibility warnings (ported from Nuvio KE's DecodeCapability, Spec 65 P8, GPL-3.0): which
 * codec + resolution combinations this TV has no hardware decoder for, read from the stream's
 * own name. Such streams get a warning in the list and auto-play skips them unless nothing else
 * is left. Also notes Dolby Vision on a display that only shows HDR10.
 */
object DecodeCapability {
    enum class Codec { AVC, HEVC, AV1 }
    enum class Resolution { P1080, P1440, P2160 }
    data class Shape(val codec: Codec, val resolution: Resolution)

    enum class Verdict { SOFTWARE, DV_AS_HDR10 }

    private const val TAG = "DecodeCapability"

    private val PROBED_SIZES = mapOf(
        Resolution.P1080 to (1920 to 1080),
        Resolution.P1440 to (2560 to 1440),
        Resolution.P2160 to (3840 to 2160)
    )
    private val PROBED_MIMES = mapOf(
        Codec.AV1 to MimeTypes.VIDEO_AV1,
        Codec.HEVC to MimeTypes.VIDEO_H265,
        Codec.AVC to MimeTypes.VIDEO_H264
    )

    @Volatile
    private var softwareOnly: Set<Shape>? = null

    @Volatile
    private var dvAsHdr10: Boolean = false

    /** Queries the decoders once (a binder call): run off the main thread at start. */
    fun warmUp(context: Context) {
        if (softwareOnly == null) {
            softwareOnly = probe().also { set ->
                Log.i(TAG, "softwareOnly=" + set.joinToString { "${it.codec}@${it.resolution}" })
            }
        }
        dvAsHdr10 = displayShowsDolbyVisionAsHdr10(context)
    }

    /** What this TV does to [stream] as released, or null when it plays fine (or isn't known yet). */
    fun verdict(stream: Stream): Verdict? {
        val shapes = softwareOnly ?: return null
        val text = streamText(stream)
        val codec = codecOf(text)
        val resolution = resolutionOf(text)
        if (codec != null && resolution != null && Shape(codec, resolution) in shapes) return Verdict.SOFTWARE
        if (dvAsHdr10 && DV.containsMatchIn(text)) return Verdict.DV_AS_HDR10
        return null
    }

    fun warning(stream: Stream): String? = when (verdict(stream)) {
        Verdict.SOFTWARE -> "⚠ This TV can't decode this in hardware; it may stutter."
        Verdict.DV_AS_HDR10 -> "Dolby Vision plays as HDR10 on this display."
        null -> null
    }

    fun isSoftwareOnly(stream: Stream): Boolean = verdict(stream) == Verdict.SOFTWARE

    private fun streamText(stream: Stream): String = buildString {
        append(stream.name.orEmpty()).append(' ')
        append(stream.title.orEmpty()).append(' ')
        append(stream.description.orEmpty()).append(' ')
        append(stream.behaviorHints?.filename.orEmpty())
    }

    private val R2160 = Regex("""(?i)\b(2160p|4k|uhd)\b""")
    private val R1440 = Regex("""(?i)\b1440p\b""")
    private val R1080 = Regex("""(?i)\b1080[pi]\b""")
    private val AV1 = Regex("""(?i)\bav1\b""")
    private val HEVC = Regex("""(?i)\b(hevc|x\.?265|h\.?265)\b""")
    private val AVC = Regex("""(?i)\b(avc|x\.?264|h\.?264)\b""")
    private val DV = Regex("""(?i)\b(dolby ?vision|dovi|dv)\b""")

    private fun resolutionOf(text: String): Resolution? = when {
        R2160.containsMatchIn(text) -> Resolution.P2160
        R1440.containsMatchIn(text) -> Resolution.P1440
        R1080.containsMatchIn(text) -> Resolution.P1080
        else -> null
    }

    private fun codecOf(text: String): Codec? = when {
        AV1.containsMatchIn(text) -> Codec.AV1
        HEVC.containsMatchIn(text) -> Codec.HEVC
        AVC.containsMatchIn(text) -> Codec.AVC
        else -> null
    }

    /** The probed shapes no hardware decoder takes; a codec whose query fails gives none. */
    @OptIn(UnstableApi::class)
    private fun probe(): Set<Shape> = buildSet {
        for ((codec, mime) in PROBED_MIMES) {
            val hardware = runCatching {
                MediaCodecUtil.getDecoderInfos(mime, false, false).filter { it.hardwareAccelerated }
            }.getOrNull() ?: continue
            for ((resolution, size) in PROBED_SIZES) {
                val (width, height) = size
                val supported = hardware.any { info ->
                    runCatching { info.isVideoSizeAndRateSupportedV21(width, height, Format.NO_VALUE.toDouble()) }
                        .getOrDefault(true)
                }
                if (!supported) add(Shape(codec, resolution))
            }
        }
    }

    private fun displayShowsDolbyVisionAsHdr10(context: Context): Boolean {
        @Suppress("DEPRECATION")
        val types = runCatching {
            context.getSystemService(DisplayManager::class.java)
                ?.getDisplay(Display.DEFAULT_DISPLAY)?.hdrCapabilities?.supportedHdrTypes
        }.getOrNull() ?: return false
        return Display.HdrCapabilities.HDR_TYPE_DOLBY_VISION !in types &&
            (Display.HdrCapabilities.HDR_TYPE_HDR10 in types || Display.HdrCapabilities.HDR_TYPE_HDR10_PLUS in types)
    }
}
