package dev.jordond.filmstrip.ffmpeg.internal.lowering

import dev.jordond.filmstrip.media.HdrTransfer

internal const val HDR_PRIMARIES: String = "bt2020"

internal const val HDR_MATRIX: String = "bt2020nc"

internal val HdrTransfer.ffmpegTag: String
  get() =
    when (this) {
      HdrTransfer.Pq -> "smpte2084"
      HdrTransfer.Hlg -> "arib-std-b67"
    }
