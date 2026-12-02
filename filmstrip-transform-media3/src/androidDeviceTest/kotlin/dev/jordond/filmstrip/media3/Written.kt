package dev.jordond.filmstrip.media3

import android.media.MediaExtractor
import android.media.MediaFormat
import dev.jordond.filmstrip.color.EBU_PRIMARIES
import dev.jordond.filmstrip.color.SMPTE_C_PRIMARIES
import dev.jordond.filmstrip.export.AdjustmentKind
import dev.jordond.filmstrip.export.ExportStatus
import dev.jordond.filmstrip.test.FrameCodes
import dev.jordond.filmstrip.test.ycbcrToRgb
import java.io.File

internal class Written(
  val codes: FrameCodes,
  val matrix: Int,
  val fullRange: Boolean,
  val rotationDegrees: Int = 0,
) {
  fun rgbAt(
    fx: Float,
    fy: Float,
  ): Triple<Int, Int, Int> {
    val (storedX, storedY) = storedPointOf(fx, fy)
    val (y, cb, cr) = codes.codesAt(storedX, storedY)
    val (red, green, blue) = ycbcrToRgb(y, cb, cr, matrix, UNSPECIFIED, UNSPECIFIED, fullRange)
    return Triple(red, green, blue)
  }

  fun pixelAt(
    column: Int,
    row: Int,
  ): Triple<Int, Int, Int> {
    val turned = rotationDegrees == QUARTER_TURN || rotationDegrees == THREE_QUARTER_TURN
    val shownWidth = if (turned) codes.size.height else codes.size.width
    val shownHeight = if (turned) codes.size.width else codes.size.height
    val (fx, fy) = storedPointOf((column + 0.5f) / shownWidth, (row + 0.5f) / shownHeight)
    val storedX = (fx * codes.size.width).toInt().coerceIn(0, codes.size.width - 1)
    val storedY = (fy * codes.size.height).toInt().coerceIn(0, codes.size.height - 1)
    val (red, green, blue) =
      ycbcrToRgb(
        codes.lumaAt(storedX, storedY),
        codes.cbAt(storedX / 2, storedY / 2),
        codes.crAt(storedX / 2, storedY / 2),
        matrix,
        UNSPECIFIED,
        UNSPECIFIED,
        fullRange,
      )
    return Triple(red, green, blue)
  }

  private fun storedPointOf(
    fx: Float,
    fy: Float,
  ): Pair<Float, Float> =
    when (rotationDegrees) {
      0 -> fx to fy
      QUARTER_TURN -> fy to 1f - fx
      HALF_TURN -> 1f - fx to 1f - fy
      THREE_QUARTER_TURN -> 1f - fy to fx
      else -> error("a container turns a frame by a quarter at a time, not $rotationDegrees degrees")
    }
}

internal fun colorTagOf(video: File): Pair<Int, Boolean> {
  val format = videoFormatOf(video)
  val standard = format.getInteger(MediaFormat.KEY_COLOR_STANDARD)
  val matrix = checkNotNull(MATRIX_OF_STANDARD[standard]) { "$video records color standard $standard" }
  return matrix to (format.getInteger(MediaFormat.KEY_COLOR_RANGE) == MediaFormat.COLOR_RANGE_FULL)
}

internal fun Written.primariesFrom(finished: ExportStatus.Success): Int {
  val retagged = finished.adjustments.any { it.kind == AdjustmentKind.ColorSpaceChanged }
  return if (retagged) BT709_CODE_POINT else PRIMARIES_OF_MATRIX.getValue(matrix)
}

internal fun rotationOf(video: File): Int {
  val format = videoFormatOf(video)
  return if (format.containsKey(MediaFormat.KEY_ROTATION)) format.getInteger(MediaFormat.KEY_ROTATION) else 0
}

private fun videoFormatOf(video: File): MediaFormat {
  val extractor = MediaExtractor()
  try {
    extractor.setDataSource(video.path)
    return (0 until extractor.trackCount)
      .map(extractor::getTrackFormat)
      .first { it.getString(MediaFormat.KEY_MIME)?.startsWith("video/") == true }
  } finally {
    extractor.release()
  }
}

internal val MATRIX_OF_STANDARD =
  mapOf(
    MediaFormat.COLOR_STANDARD_BT709 to 1,
    MediaFormat.COLOR_STANDARD_BT601_PAL to 5,
    MediaFormat.COLOR_STANDARD_BT601_NTSC to 6,
    MediaFormat.COLOR_STANDARD_BT2020 to 9,
  )

private const val BT709_CODE_POINT = 1
private val PRIMARIES_OF_MATRIX =
  mapOf(
    BT709_CODE_POINT to BT709_CODE_POINT,
    EBU_PRIMARIES to EBU_PRIMARIES,
    SMPTE_C_PRIMARIES to SMPTE_C_PRIMARIES,
  )
private const val UNSPECIFIED = 2
private const val QUARTER_TURN = 90
private const val HALF_TURN = 180
private const val THREE_QUARTER_TURN = 270
