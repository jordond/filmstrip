package dev.jordond.filmstrip.player

import android.media.MediaExtractor
import android.media.MediaFormat
import dev.jordond.filmstrip.color.YcbcrReading
import dev.jordond.filmstrip.color.evaluator
import dev.jordond.filmstrip.color.ycbcrReading
import dev.jordond.filmstrip.test.FrameCodes
import dev.jordond.filmstrip.test.TestFrame
import io.kotest.matchers.shouldBe
import java.io.File
import kotlin.math.roundToInt

internal fun TestFrame.bt709Luma(): TestFrame {
  val weights = krKbOf(BT709_MATRIX)
  val grey = pixels.copyOf()
  for (pixel in 0 until size.width * size.height) {
    val base = pixel * CHANNELS
    val luma = weights.lumaOf(codeAt(base), codeAt(base + 1), codeAt(base + 2)).roundToInt().toByte()
    repeat(RGB) { grey[base + it] = luma }
  }
  return TestFrame(grey, size)
}

internal fun TestFrame.cbCodeAt(
  x: Int,
  y: Int,
  matrix: Int,
): Int {
  val weights = krKbOf(matrix)
  val base = (y * size.width + x) * CHANNELS
  val red = codeAt(base)
  val green = codeAt(base + 1)
  val blue = codeAt(base + 2)
  return chromaCode((blue - weights.lumaOf(red, green, blue)) / (2 * (1 - weights.kb)))
}

internal fun TestFrame.crCodeAt(
  x: Int,
  y: Int,
  matrix: Int,
): Int {
  val weights = krKbOf(matrix)
  val base = (y * size.width + x) * CHANNELS
  val red = codeAt(base)
  val green = codeAt(base + 1)
  val blue = codeAt(base + 2)
  return chromaCode((red - weights.lumaOf(red, green, blue)) / (2 * (1 - weights.kr)))
}

internal fun limitedRangeMatrixOf(file: File): Int {
  val extractor = MediaExtractor().apply { setDataSource(file.path) }
  try {
    val format =
      (0 until extractor.trackCount)
        .map { extractor.getTrackFormat(it) }
        .first { it.getString(MediaFormat.KEY_MIME).orEmpty().startsWith("video/") }
    format.getInteger(MediaFormat.KEY_COLOR_RANGE) shouldBe MediaFormat.COLOR_RANGE_LIMITED
    return when (val standard = format.getInteger(MediaFormat.KEY_COLOR_STANDARD)) {
      MediaFormat.COLOR_STANDARD_BT709 -> BT709_MATRIX
      MediaFormat.COLOR_STANDARD_BT601_NTSC -> BT601_NTSC_MATRIX
      MediaFormat.COLOR_STANDARD_BT601_PAL -> BT601_PAL_MATRIX
      else -> error("$file records color standard $standard")
    }
  } finally {
    extractor.release()
  }
}

internal fun FrameCodes.toLimitedRangeFrame(matrix: Int): TestFrame {
  val reading = ycbcrReading(matrix, UNSPECIFIED, UNSPECIFIED).evaluator(EIGHT_BITS, fullRange = false)
  val pixels = ByteArray(size.width * size.height * CHANNELS)
  val rgb = DoubleArray(RGB)
  for (y in 0 until size.height) {
    for (x in 0 until size.width) {
      reading.rgb(lumaAt(x, y), cbAt(x / 2, y / 2), crAt(x / 2, y / 2), rgb)
      val base = (y * size.width + x) * CHANNELS
      repeat(RGB) { pixels[base + it] = (rgb[it] * FULL_CODE).roundToInt().toByte() }
      pixels[base + RGB] = BYTE_MASK.toByte()
    }
  }
  return TestFrame(pixels, size)
}

private fun krKbOf(matrix: Int): YcbcrReading.KrKb = ycbcrReading(matrix, UNSPECIFIED, UNSPECIFIED) as YcbcrReading.KrKb

private fun YcbcrReading.KrKb.lumaOf(
  red: Int,
  green: Int,
  blue: Int,
): Double = kr * red + (1 - kr - kb) * green + kb * blue

private fun TestFrame.codeAt(index: Int): Int = pixels[index].toInt() and BYTE_MASK

private fun chromaCode(difference: Double): Int = (CHROMA_MIDDLE + difference * CHROMA_SPAN / FULL_CODE).roundToInt()

internal const val BT709_MATRIX = 1
internal const val BT601_NTSC_MATRIX = 6
internal const val BT601_PAL_MATRIX = 5

private const val EIGHT_BITS = 8

private const val UNSPECIFIED = 2
private const val CHROMA_MIDDLE = 128
private const val CHROMA_SPAN = 224
private const val FULL_CODE = 255.0
private const val CHANNELS = 4
private const val RGB = 3
private const val BYTE_MASK = 0xFF
