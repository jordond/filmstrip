package dev.jordond.filmstrip.effects.overlay

import kotlin.math.abs
import kotlin.math.roundToInt

internal const val INK_STEPS: Int = 3

internal fun glyphInkReach(coverage: Int): Double = INK_STEPS * TOP_CODE.toDouble() / coverage

internal fun platedSamples(
  glyphs: ByteArray,
  text: Int,
  plate: Int?,
  samples: ShortArray = ShortArray(glyphs.size),
): ShortArray {
  require(samples.size == glyphs.size) { "${glyphs.size} glyph bytes are laid into ${samples.size} samples" }
  val textAlpha = levelOf(text, ALPHA_SHIFT)
  val plateAlpha = plate?.let { levelOf(it, ALPHA_SHIFT) } ?: 0.0
  val ink = IntArray(RGB_CHANNELS) { codeOf(text, RGB_SHIFTS[it]) }
  val plateColor = DoubleArray(RGB_CHANNELS) { channel -> plate?.let { levelOf(it, RGB_SHIFTS[channel]) } ?: 0.0 }

  for (texel in glyphs.indices step RGBA_CHANNELS) {
    val coverage = glyphs.codeAt(texel + ALPHA)
    val over = textAlpha * coverage / TOP_CODE
    val under = plateAlpha * (1 - over)
    val alpha = over + under
    if (alpha <= 0.0) {
      samples.fill(0, texel, texel + RGBA_CHANNELS)
      continue
    }
    val inked = coverage == 0 || glyphs.isInk(texel, coverage, ink)
    for (channel in 0 until RGB_CHANNELS) {
      val glyph = (if (inked) ink[channel] else glyphs.codeAt(texel + channel)).toDouble() / TOP_CODE
      samples[texel + channel] = sampleOf((glyph * over + plateColor[channel] * under) / alpha)
    }
    samples[texel + ALPHA] = sampleOf(alpha)
  }
  return samples
}

private fun ByteArray.isInk(
  texel: Int,
  coverage: Int,
  ink: IntArray,
): Boolean {
  val reach = glyphInkReach(coverage)
  return (0 until RGB_CHANNELS).all { abs(codeAt(texel + it) - ink[it]) <= reach }
}

private fun ByteArray.codeAt(index: Int): Int = this[index].toInt() and BYTE_MASK

private fun codeOf(
  argb: Int,
  shift: Int,
): Int = (argb ushr shift) and BYTE_MASK

private fun levelOf(
  argb: Int,
  shift: Int,
): Double = codeOf(argb, shift).toDouble() / TOP_CODE

private fun sampleOf(level: Double): Short = (level.coerceIn(0.0, 1.0) * TOP_SAMPLE).roundToInt().toShort()

private const val RGBA_CHANNELS = 4
private const val RGB_CHANNELS = 3
private const val ALPHA = 3
private const val ALPHA_SHIFT = 24
private val RGB_SHIFTS = intArrayOf(16, 8, 0)
private const val BYTE_MASK = 0xFF
