package dev.jordond.filmstrip.ffmpeg

import dev.jordond.filmstrip.effect.EffectSpec
import dev.jordond.filmstrip.effects.color.Brightness
import dev.jordond.filmstrip.effects.color.ColorMatrix
import dev.jordond.filmstrip.effects.color.Contrast
import dev.jordond.filmstrip.effects.color.HueRotate
import dev.jordond.filmstrip.effects.color.Saturation
import dev.jordond.filmstrip.effects.color.colorMatrixOf
import dev.jordond.filmstrip.effects.overlay.fade
import dev.jordond.filmstrip.ffmpeg.internal.lowering.render
import io.kotest.matchers.shouldBe
import java.util.Locale
import kotlin.test.Test

/**
 * Colour effects lowered onto the graph: brightness, contrast, saturation and hue as lookup tables, and a
 * colour matrix as a table or a file.
 */
class EffectColorLoweringTest : EffectLoweringCase() {
  @Test
  fun `lowers brightness onto a lookup table`() {
    chainOf(Brightness(0.5f)) shouldBe lutrgb(Brightness(0.5f))
  }

  // A factor above 1f brightens, and is spelled out the same way rather than clamped to a fade.
  @Test
  fun `lowers a brightening factor too`() {
    chainOf(Brightness(1.5f)) shouldBe lutrgb(Brightness(1.5f))
  }

  // colorchannelmixer caps its gains at 2 and fails the whole graph above that rather than
  // clamping, so a bright enough factor has to lower to a lut instead.
  @Test
  fun `lowers a factor past what a channel mixer would take`() {
    chainOf(Brightness(3f)) shouldBe lutrgb(Brightness(3f))
  }

  @Test
  fun `reads a negative factor as black`() {
    chainOf(Brightness(-2f)) shouldBe lutrgb(Brightness(-2f))
  }

  // A contrast leaves each channel reading only itself, so it lowers to the same table a brightness
  // does. The bias is what pivots it on the middle of the range instead of on black, and it comes
  // off the shared matrix rather than a copy of it.
  @Test
  fun `lowers a contrast onto a lookup table that pivots on mid grey`() {
    chainOf(Contrast(1.5f)) shouldBe lutrgb(Contrast(1.5f))
  }

  // A saturation mixes the three channels, so there is no per-channel table to write it as and the
  // matrix travels as a file the graph names instead. The placeholder reaches the rendered text as
  // it was written, which is what lets the backend find it again and swap in the path.
  @Test
  fun `lowers a saturation onto a three-dimensional table`() {
    val spec = Saturation(0.5f)
    val fragment = fragmentOf(spec)
    val sidecar = fragment.sidecars.single()

    sidecar.extension shouldBe "cube"
    fragment.chain.render() shouldBe "lut3d=file=${sidecar.placeholder}"
    sidecar.bytes.decodeToString() shouldBe cube(spec)
  }

  // A whole turn leaves cross terms around 1e-16 out of its trig. Read as a mix it would lower to a cube, whose
  // interpolation moves code values, so it lowers to the per-channel table instead.
  @Test
  fun `a whole turn of hue lowers to the per-channel table`() {
    fragmentOf(HueRotate(360f)).sidecars shouldBe emptyList()
  }

  @Test
  fun `a matrix with cross terms and a bias lowers to a file`() {
    val spec = ColorMatrix(rr = 0.8f, rg = 0.2f, rBias = 0.1f, gg = 0.9f, bb = 1.1f, bBias = -0.05f)
    val fragment = fragmentOf(spec)

    fragment.chain.render() shouldBe "lut3d=file=${fragment.sidecars.single().placeholder}"
    fragment.sidecars
      .single()
      .bytes
      .decodeToString() shouldBe cube(spec)
  }

  // Two entries near the largest float sum past it, which a Float sum writes as Infinity. Each corner is held at the
  // largest float instead, the widest number the shared matrix takes.
  @Test
  fun `entries near the largest float write no infinity into the file`() {
    val spec = ColorMatrix(rr = Float.MAX_VALUE, rg = Float.MAX_VALUE, gg = -Float.MAX_VALUE, gb = -Float.MAX_VALUE)
    val written =
      fragmentOf(spec)
        .sidecars
        .single()
        .bytes
        .decodeToString()

    written.contains("Infinity") shouldBe false
    val corners =
      written.lines().drop(1).filter { it.isNotBlank() }.map { line ->
        line.split(" ").map(String::toDouble)
      }
    corners[3][0] shouldBe Float.MAX_VALUE.toDouble()
    corners[6][1] shouldBe -Float.MAX_VALUE.toDouble()
  }

  // The fold that merges a run of color effects can land on a matrix whose off-diagonal entries
  // all cancelled, and that one is three independent lines like any other.
  @Test
  fun `a diagonal matrix lowers to the per-channel table rather than a file`() {
    val spec = ColorMatrix(rr = 1.2f, rBias = -0.1f, gg = 0.9f, gBias = 0.05f, bb = 1.1f, bBias = 0.2f)

    chainOf(spec) shouldBe lutrgb(spec)
    fragmentOf(spec).sidecars shouldBe emptyList()
  }

  // The table this spec's own matrix spells, so a lowering that reached for a different matrix
  // fails here rather than agreeing with a number copied out of the shared layer.
  private fun lutrgb(spec: EffectSpec): String {
    val matrix = checkNotNull(colorMatrixOf(spec))

    return "lutrgb=r=${channel(matrix.rr, matrix.rBias)}" +
      ":g=${channel(matrix.gg, matrix.gBias)}" +
      ":b=${channel(matrix.bb, matrix.bBias)}"
  }

  private fun channel(
    scale: Float,
    bias: Float,
  ): String = "clip(round(val*$scale+$bias*maxval)\\,minval\\,maxval)"

  // The eight corners of the unit cube, red varying fastest and blue slowest, each one the matrix
  // applied in Double with nothing clamped to the unit range, so that a corner past white still
  // lands on the line lut3d interpolates along.
  private fun cube(spec: EffectSpec): String {
    val matrix = checkNotNull(colorMatrixOf(spec))

    return buildString {
      appendLine("LUT_3D_SIZE 2")
      for (blue in 0..1) {
        for (green in 0..1) {
          for (red in 0..1) {
            val r =
              matrix.rr.toDouble() * red + matrix.rg.toDouble() * green + matrix.rb.toDouble() * blue + matrix.rBias
            val g =
              matrix.gr.toDouble() * red + matrix.gg.toDouble() * green + matrix.gb.toDouble() * blue + matrix.gBias
            val b =
              matrix.br.toDouble() * red + matrix.bg.toDouble() * green + matrix.bb.toDouble() * blue + matrix.bBias
            appendLine("${entry(r)} ${entry(g)} ${entry(b)}")
          }
        }
      }
    }
  }

  private fun entry(value: Double): String = String.format(Locale.ROOT, "%.7f", value)
}
