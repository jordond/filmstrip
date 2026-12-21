package dev.jordond.filmstrip.ffmpeg.internal.probe

import dev.jordond.filmstrip.ffmpeg.internal.process.Toolchain
import dev.jordond.filmstrip.media.CodecKind
import dev.jordond.filmstrip.media.MediaInfo
import dev.jordond.filmstrip.media.VideoTrackInfo

internal fun libvpxAlphaDecoder(codec: CodecKind): String? =
  when (codec) {
    CodecKind.Vp9 -> "libvpx-vp9"
    CodecKind.Vp8 -> "libvpx"
    else -> null
  }

internal class LayerRead(
  val alphaMode: Boolean,
  val viewCount: Int,
)

internal fun parseLayerRead(output: String): LayerRead? {
  val video = parseProbeSections(output).firstOrNull { it.name == "STREAM" && it["codec_type"] == "video" }
  return video?.let {
    LayerRead(
      alphaMode = it["TAG:alpha_mode"] == "1",
      viewCount = it["view_ids_available"].orEmpty().split(',').count { id -> id.isNotBlank() },
    )
  }
}

internal fun MediaInfo.withLibvpxAlpha(
  layer: LayerRead?,
  toolchain: Toolchain,
): MediaInfo {
  val decoder = video?.let { libvpxAlphaDecoder(it.codec.kind) } ?: return this
  return if (layer?.alphaMode == true && toolchain.hasDecoder(decoder)) keepingAlpha() else this
}

internal fun MediaInfo.keepingAlpha(): MediaInfo =
  MediaInfo(
    duration = duration,
    video = video?.keepingAlpha(),
    audioTracks = audioTracks,
    isExportable = isExportable,
  )

private fun VideoTrackInfo.keepingAlpha(): VideoTrackInfo =
  VideoTrackInfo(
    codedSize = codedSize,
    displaySize = displaySize,
    rotationDegrees = rotationDegrees,
    pixelAspectRatio = pixelAspectRatio,
    frameRate = frameRate,
    codec = codec,
    bitDepth = bitDepth,
    colorSpace = colorSpace,
    hdrTransfer = hdrTransfer,
    bitrate = bitrate,
    hasAlpha = true,
  )
