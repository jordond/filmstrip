package dev.jordond.filmstrip.ffmpeg.internal.picture

import dev.jordond.filmstrip.color.YcbcrCoding
import dev.jordond.filmstrip.color.YcbcrEvaluator
import dev.jordond.filmstrip.color.YcbcrReading
import dev.jordond.filmstrip.color.equivalentCode
import dev.jordond.filmstrip.color.evaluator
import dev.jordond.filmstrip.media.CodecKind

internal sealed interface PictureRoute {
  class Converted(
    val filter: String,
  ) : PictureRoute

  class Planes(
    val filter: String,
    val bitDepth: Int,
    val evaluator: YcbcrEvaluator,
    val reading: YcbcrReading,
    val fullRange: Boolean,
  ) : PictureRoute

  class Refused(
    val reason: String,
  ) : PictureRoute
}

internal fun pictureRoute(coding: YcbcrCoding?): PictureRoute {
  if (coding == null || !coding.colorKnown) return PictureRoute.Converted(PASS_THROUGH)
  coding.refusal?.let { return PictureRoute.Refused(it) }
  val reading = coding.reading
  if (swscaleMatrix(reading) != null) return PictureRoute.Converted(ycbcrScale(coding))

  val bitDepth =
    coding.bitDepth ?: return PictureRoute.Refused(
      if (coding.codec == CodecKind.Other) otherCodecDepthReason(coding.matrix) else unknownDepthReason(coding.matrix),
    )
  val filter =
    if (reading == YcbcrReading.Identity) {
      "mergeplanes=map0s=0:map0p=0:map1s=0:map1p=1:map2s=0:map2p=2:format=${planarYuv(bitDepth)}"
    } else {
      "setparams=colorspace=bt709,${resampled(bitDepth, coding.fullRange)}"
    }
  return PictureRoute.Planes(filter, bitDepth, reading.evaluator(bitDepth, coding.fullRange), reading, coding.fullRange)
}

internal fun ycbcrScale(coding: YcbcrCoding): String {
  val matrix = requireNotNull(swscaleMatrix(coding.reading)) { "swscale has no matrix for ${coding.reading}" }
  val bitDepth = coding.bitDepth
  val hop =
    if (bitDepth != null && !coding.unsubsampled && coding.chromaFormat != MONOCHROME) {
      "${resampled(bitDepth, coding.fullRange)},"
    } else {
      ""
    }
  return "${hop}scale=in_color_matrix=$matrix:in_range=${range(coding.fullRange)}:flags=full_chroma_int"
}

private fun swscaleMatrix(reading: YcbcrReading): String? =
  (reading as? YcbcrReading.KrKb)?.equivalentCode()?.let(SWSCALE_MATRICES::get)

private fun resampled(
  bitDepth: Int,
  fullRange: Boolean,
): String {
  val range = range(fullRange)
  return "scale=in_range=$range:out_range=$range,format=${planarYuv(bitDepth)}"
}

private fun range(fullRange: Boolean): String = if (fullRange) "pc" else "tv"

internal fun planarYuv(bitDepth: Int): String = if (bitDepth == EIGHT_BITS) "yuv444p" else "yuv444p${bitDepth}le"

private val SWSCALE_MATRICES =
  mapOf(
    1 to "bt709",
    4 to "fcc",
    6 to "smpte170m",
    7 to "smpte240m",
    9 to "bt2020",
  )

internal fun unknownDepthReason(matrix: Int): String =
  "The picture names matrix $matrix, which ffmpeg cannot convert, and the file does not state its sample depth, so " +
    "this overlay picture cannot be drawn."

internal fun otherCodecDepthReason(matrix: Int): String =
  "The picture names matrix $matrix, which ffmpeg cannot convert, and filmstrip reads the sample depth it needs to " +
    "convert one itself only for AV1 and HEVC pictures, so this overlay picture cannot be drawn."

internal const val EIGHT_BITS = 8

internal const val PASS_THROUGH = "null"

private const val MONOCHROME = 0
