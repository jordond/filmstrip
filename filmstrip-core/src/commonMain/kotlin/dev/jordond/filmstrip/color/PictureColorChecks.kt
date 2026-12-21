package dev.jordond.filmstrip.color

import dev.jordond.filmstrip.color.icc.GreyProfile
import kotlin.math.abs

internal fun PictureColor.describes(channels: Int?): Boolean =
  when (this) {
    is Icc -> parsed?.let { channels == null || channels == if (it is GreyProfile) 1 else 3 } == true
    is Cicp, is PngGamma -> channels == null || channels == 1 || channels == 3
  }

internal val PictureColor.isSrgb: Boolean
  get() =
    when (this) {
      is Icc -> {
        false
      }
      is Cicp -> {
        isSupported && primaries == SRGB_PRIMARIES && transfer == SRGB_TRANSFER
      }
      is PngGamma -> {
        (gamma == null || abs(gamma - SRGB_PNG_GAMMA) <= 1) &&
          (chromaticities == null || chromaticities == REC709_CHROMATICITIES)
      }
    }

private const val SRGB_PNG_GAMMA = 45455
