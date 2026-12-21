package dev.jordond.filmstrip.test

import dev.jordond.filmstrip.color.evaluator
import dev.jordond.filmstrip.color.ycbcrReading
import kotlin.math.roundToInt

public fun ycbcrToRgb(
  y: Int,
  cb: Int,
  cr: Int,
  matrix: Int,
  primaries: Int,
  transfer: Int,
  fullRange: Boolean,
  bitDepth: Int = 8,
): IntArray {
  val rgb = ycbcrReading(matrix, primaries, transfer).evaluator(bitDepth, fullRange).rgb(y, cb, cr)
  return IntArray(rgb.size) { (rgb[it] * MAX_CODE).roundToInt() }
}

private const val MAX_CODE = 255
