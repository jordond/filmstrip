package dev.jordond.filmstrip.player

import dev.jordond.filmstrip.color.YcbcrReading
import dev.jordond.filmstrip.color.ycbcrReading
import dev.jordond.filmstrip.test.TestFrame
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

private fun krKbOf(matrix: Int): YcbcrReading.KrKb = ycbcrReading(matrix, UNSPECIFIED, UNSPECIFIED) as YcbcrReading.KrKb

private fun YcbcrReading.KrKb.lumaOf(
  red: Int,
  green: Int,
  blue: Int,
): Double = kr * red + (1 - kr - kb) * green + kb * blue

private fun TestFrame.codeAt(index: Int): Int = pixels[index].toInt() and BYTE_MASK

private fun chromaCode(difference: Double): Int = (CHROMA_MIDDLE + difference * CHROMA_SPAN / FULL_CODE).roundToInt()

internal const val BT709_MATRIX = 1

private const val UNSPECIFIED = 2
private const val CHROMA_MIDDLE = 128
private const val CHROMA_SPAN = 224
private const val FULL_CODE = 255.0
private const val CHANNELS = 4
private const val RGB = 3
private const val BYTE_MASK = 0xFF
