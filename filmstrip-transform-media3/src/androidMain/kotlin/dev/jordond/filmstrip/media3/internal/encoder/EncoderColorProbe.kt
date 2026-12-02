package dev.jordond.filmstrip.media3.internal.encoder

import androidx.media3.common.C
import androidx.media3.common.ColorInfo
import dev.jordond.filmstrip.color.rgbMatrix
import dev.jordond.filmstrip.color.ycbcrReading
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

internal fun interface EncoderColorProbe {
  fun written(request: EncoderColorRequest): WrittenColor
}

internal data class EncoderColorRequest(
  val encoder: String,
  val mimeType: String,
  val tier: SizeTier,
  val requested: ColorInfo,
)

internal enum class SizeTier(
  val width: Int,
  val height: Int,
) {
  SD(720, 576),
  HD(1920, 1080),
  UHD(3840, 2160),
  ;

  companion object {
    fun of(
      width: Int,
      height: Int,
    ): SizeTier {
      val longer = max(width, height)
      val shorter = min(width, height)
      return entries.firstOrNull { longer <= it.width && shorter <= it.height } ?: UHD
    }
  }
}

internal sealed interface WrittenColor {
  data class Measured(
    val color: ColorInfo,
  ) : WrittenColor

  data class Unclear(
    val reason: String,
    val kept: Boolean = true,
  ) : WrittenColor {
    companion object {
      fun outOfTime(reason: String): Unclear = Unclear(reason, kept = false)
    }
  }
}

internal fun nearestColor(
  codes: Triple<Int, Int, Int>,
  requested: ColorInfo,
): ColorInfo? {
  val (nearest, distance) =
    CANDIDATES
      .map { candidate -> candidate to fromGreen(codes, candidate) }
      .minBy { it.second }
  if (distance > GREEN_TOLERANCE) return null
  return requested
    .buildUpon()
    .setColorSpace(nearest.colorSpace)
    .setColorRange(nearest.colorRange)
    .build()
}

internal fun fromGreen(
  codes: Triple<Int, Int, Int>,
  candidate: GreenCandidate,
): Double {
  val matrix = if (candidate.colorSpace == C.COLOR_SPACE_BT601) BT601_MATRIX else BT709_MATRIX
  val reading = ycbcrReading(matrix, UNSPECIFIED, UNSPECIFIED)
  val decode = checkNotNull(reading.rgbMatrix(EIGHT_BIT, candidate.colorRange == C.COLOR_RANGE_FULL))
  val (red, green, blue) = decode.rgb(codes.first.toDouble(), codes.second.toDouble(), codes.third.toDouble())
  return maxOf(abs(red), abs(green - 1.0), abs(blue))
}

internal data class GreenCandidate(
  val colorSpace: Int,
  val colorRange: Int,
)

internal val CANDIDATES: List<GreenCandidate> =
  listOf(C.COLOR_SPACE_BT601, C.COLOR_SPACE_BT709).flatMap { space ->
    listOf(C.COLOR_RANGE_LIMITED, C.COLOR_RANGE_FULL).map { range -> GreenCandidate(space, range) }
  }

internal const val GREEN_TOLERANCE = 0.034

private const val BT709_MATRIX = 1
private const val BT601_MATRIX = 6
private const val UNSPECIFIED = 2
private const val EIGHT_BIT = 8
