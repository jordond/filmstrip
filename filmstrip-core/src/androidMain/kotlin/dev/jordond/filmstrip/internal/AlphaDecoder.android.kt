package dev.jordond.filmstrip.internal

import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaFormat
import android.os.Build
import dev.jordond.filmstrip.InternalFilmstripApi
import dev.jordond.filmstrip.media.CodecKind

/**
 * The name of the platform's software decoder for the alpha stream of a VP8, VP9 or HEVC track, or null when [codec] is
 * none of them or the device lists no software decoder for it.
 *
 * The decoder is the first listed one that runs in software. From API 29 that is the one the platform flags, and
 * below it the one named by the Android or Google software codec prefixes. The hardware decoder is left alone for the
 * picture.
 */
@InternalFilmstripApi
public fun alphaDecoderOf(codec: CodecKind): String? {
  val mime =
    when (codec) {
      CodecKind.Vp9 -> VP9_MIME
      CodecKind.Vp8 -> VP8_MIME
      CodecKind.Hevc -> MediaFormat.MIMETYPE_VIDEO_HEVC
      else -> return null
    }
  return MediaCodecList(MediaCodecList.REGULAR_CODECS)
    .codecInfos
    .firstOrNull {
      !it.isEncoder && it.supportedTypes.any { type -> type.equals(mime, ignoreCase = true) } &&
        it.runsInSoftware()
    }?.name
}

private fun MediaCodecInfo.runsInSoftware(): Boolean =
  (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && isSoftwareOnly) ||
    SOFTWARE_PREFIXES.any { name.startsWith(it, ignoreCase = true) }

private const val VP9_MIME = "video/x-vnd.on2.vp9"
private const val VP8_MIME = "video/x-vnd.on2.vp8"
private val SOFTWARE_PREFIXES = listOf("c2.android.", "OMX.google.")
