package dev.jordond.filmstrip.test

import android.media.MediaCodecInfo
import android.media.MediaCodecList

public fun decodesTenBitHevc(): Boolean =
  MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.any { codec ->
    !codec.isEncoder &&
      codec.supportedTypes.any { it.equals(HEVC_MIME, ignoreCase = true) } &&
      codec.getCapabilitiesForType(HEVC_MIME).profileLevels.any { it.profile in TEN_BIT_HEVC_PROFILES }
  }

private const val HEVC_MIME = "video/hevc"

private val TEN_BIT_HEVC_PROFILES =
  setOf(
    MediaCodecInfo.CodecProfileLevel.HEVCProfileMain10,
    MediaCodecInfo.CodecProfileLevel.HEVCProfileMain10HDR10,
    MediaCodecInfo.CodecProfileLevel.HEVCProfileMain10HDR10Plus,
  )
