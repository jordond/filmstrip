package dev.jordond.filmstrip.test

import dev.jordond.filmstrip.color.ArgbColor
import dev.jordond.filmstrip.color.linearToSrgb
import dev.jordond.filmstrip.color.srgbToLinear
import kotlin.math.abs
import kotlin.math.pow

public object AuthoredColors {
  public val MID_GREY: ArgbColor = ArgbColor(0xFF808080)

  public val MID_GREEN: ArgbColor = ArgbColor(0xFF308020)

  public val COLORS: List<ArgbColor> = listOf(MID_GREY, MID_GREEN)

  public val MID_RANGE: IntRange = 64..192

  public fun colorManaged(code: Int): Float = srgbToLinear(code / FULL_SCALE).pow(1f / MANAGED_GAMMA) * FULL_SCALE

  public fun colorManagedFromFrame(code: Int): Float = linearToSrgb((code / FULL_SCALE).pow(MANAGED_GAMMA)) * FULL_SCALE

  public val TOLERANCE: Float =
    COLORS
      .flatMap { channelsOf(it) }
      .filter { it in MID_RANGE }
      .flatMap { code -> listOf(abs(colorManaged(code) - code), abs(colorManagedFromFrame(code) - code)) }
      .min() * TOLERANCE_SHARE

  public fun channelsOf(color: ArgbColor): List<Int> = channelsOf(color.argb)

  public fun channelsOf(argb: Int): List<Int> = listOf(argb shr 16 and 0xFF, argb shr 8 and 0xFF, argb and 0xFF)

  internal const val FULL_SCALE = 255f

  private const val TOLERANCE_SHARE = 0.45f
  private const val MANAGED_GAMMA = 2.4f
}
