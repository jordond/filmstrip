package dev.jordond.filmstrip.ffmpeg.support

import dev.jordond.filmstrip.edit.outputSlotTime
import dev.jordond.filmstrip.effects.filters.tape.TapeLook
import dev.jordond.filmstrip.effects.filters.tape.TapePictureParams
import dev.jordond.filmstrip.effects.filters.tape.TapePictureSignal
import dev.jordond.filmstrip.media.FrameRate
import io.kotest.assertions.withClue
import kotlin.math.abs
import kotlin.time.DurationUnit
import io.kotest.matchers.doubles.shouldBeLessThan as shouldBeBelow

internal fun lumaPlaneOf(
  vhs: TapeLook,
  tick: Int,
  column: Int,
  y: Int,
  source: (Double) -> DoubleArray,
  width: Int = VHS_WIDTH,
  height: Int = VHS_HEIGHT,
  params: TapePictureParams = TapePictureParams.of(vhs),
): Double {
  val x = (column + 0.5) / width
  val row = TapePictureSignal.virtualRow(y, height)
  val ycc = yccOf(TapePictureSignal.pixelAt(x, row, tick, vhs.seed, width, params, source.texelsOver(width)))
  return VHS_LUMA_BLACK + VHS_LUMA_SPAN * ycc[0]
}

internal fun chromaPlanesOf(
  vhs: TapeLook,
  tick: Int,
  column: Int,
  planeRow: Int,
  source: (Double) -> DoubleArray,
  params: TapePictureParams = TapePictureParams.of(vhs),
): DoubleArray {
  val x = (column + 0.5) / (VHS_WIDTH / 2)
  val row = TapePictureSignal.virtualRow(planeRow, VHS_HEIGHT / 2)
  val ycc =
    yccOf(
      TapePictureSignal.pixelAt(
        x,
        row,
        tick,
        vhs.seed,
        VHS_WIDTH,
        params,
        source.texelsOver(VHS_WIDTH),
      ),
    )
  return doubleArrayOf(VHS_CHROMA_ZERO + VHS_CHROMA_SPAN * ycc[1], VHS_CHROMA_ZERO + VHS_CHROMA_SPAN * ycc[2])
}

internal fun assertReadsSignal(
  frame: ByteArray,
  vhs: TapeLook,
  width: Int,
  height: Int,
  slot: Int,
  source: (Double) -> DoubleArray,
  lumaCodes: Double = VHS_LUMA_CODES,
) {
  val tick = tickOf(slot)
  val rows = (0 until height step height / VHS_ROWS_READ) + (height - 1)
  val columns = (width / VHS_COLUMNS_READ until width step width / VHS_COLUMNS_READ)
  rows.forEach { y ->
    columns.forEach { column ->
      val read = yccOf(readRgb(frame, width, column, y))
      val luma = yccOf(lumaSampleSignal(vhs, tick, column, y, width, height, source))
      val chroma = yccOf(chromaSampleSignal(vhs, tick, column, y, width, height, source))
      withClue("row $y column $column") {
        abs(read[0] - luma[0]) shouldBeBelow lumaCodes
        abs(read[1] - chroma[1]) shouldBeBelow VHS_CHROMA_CODES
        abs(read[2] - chroma[2]) shouldBeBelow VHS_CHROMA_CODES
      }
    }
  }
}

internal fun midFallOf(
  width: Int,
  height: Int,
  tick: Int,
  lookOf: (Int) -> TapeLook,
): Triple<TapeLook, Int, Int> {
  for (seed in 1..MID_FALL_SEEDS) {
    val look = lookOf(seed)
    val params = TapePictureParams.of(look)
    for (y in 0 until height) {
      val row = TapePictureSignal.virtualRow(y, height)
      for (column in 1 until width) {
        val here = TapePictureSignal.dropout(seed, tick, row, (column + 0.5) / width, params)
        val before = TapePictureSignal.dropout(seed, tick, row, (column - 0.5) / width, params)
        if (here in MID_FALL && before > here) return Triple(look, y, column)
      }
    }
  }
  error("no dropout in the middle of its fall in $MID_FALL_SEEDS seeds")
}

internal fun tickOf(slot: Int): Int =
  TapePictureSignal.tickAt(outputSlotTime(slot.toLong(), FrameRate.of(FILTER_RATE)).toDouble(DurationUnit.SECONDS))

internal fun meanLumaOffSignal(
  frame: ByteArray,
  look: TapeLook,
  slot: Int,
): Double {
  val params = TapePictureParams.of(look)
  val tick = tickOf(slot)
  val ramp = (::rampAt).texelsOver(VHS_WIDTH)
  val errors =
    (0 until VHS_HEIGHT step MEAN_STEP).flatMap { y ->
      val row = TapePictureSignal.virtualRow(y, VHS_HEIGHT)
      (0 until VHS_WIDTH step MEAN_STEP).map { x ->
        val want = TapePictureSignal.pixelAt((x + 0.5) / VHS_WIDTH, row, tick, look.seed, VHS_WIDTH, params, ramp)
        abs(yccOf(readRgb(frame, VHS_WIDTH, x, y))[0] - yccOf(want.scaled())[0])
      }
    }
  return errors.average()
}

internal fun patchLuma(
  frame: ByteArray,
  width: Int,
  x: Int,
  y: Int,
): Double = meanOverPatch(x, y) { column, line -> yccOf(readRgb(frame, width, column, line))[0] }

internal fun patchLumaOnSignal(
  look: TapeLook,
  width: Int,
  height: Int,
  x: Int,
  y: Int,
  code: Int,
): Double {
  val params = TapePictureParams.of(look)
  val tick = TapePictureSignal.tickAt(0.0)
  val grey = { _: Int -> DoubleArray(3) { code / FULL } }
  return meanOverPatch(x, y) { column, line ->
    val row = TapePictureSignal.virtualRow(line, height)
    yccOf(TapePictureSignal.pixelAt((column + 0.5) / width, row, tick, look.seed, width, params, grey).scaled())[0]
  }
}

private fun meanOverPatch(
  x: Int,
  y: Int,
  lumaAt: (Int, Int) -> Double,
): Double {
  val lines = y - PATCH_HALF until y + PATCH_HALF
  val columns = x - PATCH_HALF until x + PATCH_HALF
  return lines.sumOf { line -> columns.sumOf { column -> lumaAt(column, line) } } / (lines.count() * columns.count())
}

internal fun readRgb(
  frame: ByteArray,
  width: Int,
  x: Int,
  y: Int,
): DoubleArray = DoubleArray(3) { frame.channelAt(width, x, y, it).toDouble() }

internal fun lumaSampleSignal(
  vhs: TapeLook,
  tick: Int,
  column: Int,
  y: Int,
  width: Int,
  height: Int,
  source: (Double) -> DoubleArray,
): DoubleArray {
  val row = TapePictureSignal.virtualRow(y, height)
  val x = (column + 0.5) / width
  return TapePictureSignal
    .pixelAt(
      x,
      row,
      tick,
      vhs.seed,
      width,
      TapePictureParams.of(vhs),
      source.texelsOver(width),
    ).scaled()
}

internal fun chromaSampleSignal(
  vhs: TapeLook,
  tick: Int,
  column: Int,
  y: Int,
  width: Int,
  height: Int,
  source: (Double) -> DoubleArray,
): DoubleArray {
  val row = TapePictureSignal.virtualRow(y / 2, height / 2)
  val x = (column / 2 + 0.5) / (width / 2)
  return TapePictureSignal
    .pixelAt(
      x,
      row,
      tick,
      vhs.seed,
      width,
      TapePictureParams.of(vhs),
      source.texelsOver(width),
    ).scaled()
}

private fun DoubleArray.scaled(): DoubleArray = DoubleArray(size) { this[it] * FULL }

internal fun yccOf(rgb: DoubleArray): DoubleArray {
  val y = VHS_KR * rgb[0] + (1.0 - VHS_KR - VHS_KB) * rgb[1] + VHS_KB * rgb[2]
  return doubleArrayOf(y, (rgb[2] - y) / (2.0 * (1.0 - VHS_KB)), (rgb[0] - y) / (2.0 * (1.0 - VHS_KR)))
}

internal fun rampAt(x: Double): DoubleArray {
  val code = VHS_RAMP_LOW + x.coerceIn(0.0, 1.0) * VHS_RAMP_SPAN
  return doubleArrayOf(code, code, 1.0 - code)
}

private const val MID_FALL_SEEDS = 200
private const val MEAN_STEP = 8
private const val PATCH_HALF = 16
private val MID_FALL = 0.3..0.7
internal const val VHS_WIDTH = 640
internal const val VHS_HEIGHT = 360
internal const val VHS_ROWS_READ = 72
internal const val VHS_COLUMNS_READ = 16
internal const val VHS_RAMP_LOW = 0.25
internal const val VHS_RAMP_SPAN = 0.5
internal const val VHS_KR = 0.2126
internal const val VHS_KB = 0.0722
internal const val VHS_LUMA_BLACK = 16.0
internal const val VHS_LUMA_SPAN = 219.0
internal const val VHS_CHROMA_ZERO = 128
internal const val VHS_CHROMA_SPAN = 224.0

internal const val VHS_LUMA_CODES = 4.0
internal const val VHS_CHROMA_CODES = 2.5
