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

class EffectColorLoweringTest : EffectLoweringCase() {
  @Test
  fun `lowers brightness onto a lookup table`() {
    chainOf(Brightness(0.5f)) shouldBe lutrgb(Brightness(0.5f))
  }

  @Test
  fun `lowers a brightening factor too`() {
    chainOf(Brightness(1.5f)) shouldBe lutrgb(Brightness(1.5f))
  }

  @Test
  fun `lowers a factor past what a channel mixer would take`() {
    chainOf(Brightness(3f)) shouldBe lutrgb(Brightness(3f))
  }

  @Test
  fun `reads a negative factor as black`() {
    chainOf(Brightness(-2f)) shouldBe lutrgb(Brightness(-2f))
  }

  @Test
  fun `lowers a contrast onto a lookup table that pivots on mid grey`() {
    chainOf(Contrast(1.5f)) shouldBe lutrgb(Contrast(1.5f))
  }

  @Test
  fun `lowers a saturation onto a three-dimensional table`() {
    val spec = Saturation(0.5f)
    val fragment = fragmentOf(spec)
    val sidecar = fragment.sidecars.single()

    sidecar.extension shouldBe "cube"
    fragment.chain.render() shouldBe "lut3d=file=${sidecar.placeholder}"
    sidecar.bytes.decodeToString() shouldBe cube(spec)
  }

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

  @Test
  fun `a diagonal matrix lowers to the per-channel table rather than a file`() {
    val spec = ColorMatrix(rr = 1.2f, rBias = -0.1f, gg = 0.9f, gBias = 0.05f, bb = 1.1f, bBias = 0.2f)

    chainOf(spec) shouldBe lutrgb(spec)
    fragmentOf(spec).sidecars shouldBe emptyList()
  }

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
