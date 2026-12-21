package dev.jordond.filmstrip.media3

import dev.jordond.filmstrip.color.ArgbColor
import dev.jordond.filmstrip.color.authoredHdrNits
import dev.jordond.filmstrip.color.srgbToLinear
import dev.jordond.filmstrip.effects.media3WorkingLight
import dev.jordond.filmstrip.effects.overlay.media3HdrTexels
import dev.jordond.filmstrip.media.HdrTransfer
import io.kotest.assertions.withClue
import io.kotest.matchers.shouldBe
import kotlin.math.abs
import kotlin.test.Test

class Media3OverlayHdrTest {
  @Test
  fun `every texel read the way media3 reads it lands on the light of its authored color`() {
    HdrTransfer.entries.forEach { transfer ->
      val texels = media3HdrTexels(COLORS, transfer)

      COLORS.forEachIndexed { index, color ->
        val expected = media3WorkingLight(authoredHdrNits(ArgbColor(color)), transfer)
        CHANNEL_SHIFTS.forEachIndexed { channel, shift ->
          val code = (texels.argb[index] ushr shift) and 0xFF
          val read = texels.hdrLuminance * srgbToLinear(code / MAX_CODE)
          val slack = texels.hdrLuminance * halfCodeStep(code)
          withClue(
            "$transfer ${color.toUInt().toString(16)} channel $channel read $read, expected ${expected[channel]}",
          ) {
            (abs(read - expected[channel]) <= slack) shouldBe true
          }
        }
      }
    }
  }

  @Test
  fun `white takes the top code and the multiplier is where reference white sits`() {
    HdrTransfer.entries.forEach { transfer ->
      val texels = media3HdrTexels(intArrayOf(WHITE.argb), transfer)

      withClue("$transfer white moved off the top code") { texels.argb[0] shouldBe WHITE.argb }
      texels.hdrLuminance shouldBe media3WorkingLight(authoredHdrNits(WHITE), transfer).max()
    }
  }

  @Test
  fun `a neutral texel keeps its own code on a pq grade`() {
    val greys = IntArray(CODES) { code -> OPAQUE or (code shl 16) or (code shl 8) or code }

    media3HdrTexels(greys, HdrTransfer.Pq).argb.toList() shouldBe greys.toList()
  }

  @Test
  fun `a color past white on an hlg grade raises the multiplier rather than clipping`() {
    val white = media3WorkingLight(authoredHdrNits(WHITE), HdrTransfer.Hlg).max()
    val blue = media3WorkingLight(authoredHdrNits(BLUE), HdrTransfer.Hlg).max()
    withClue("blue does not go past white in HLG scene light, nothing to measure") { (blue > white) shouldBe true }

    media3HdrTexels(intArrayOf(WHITE.argb, BLUE.argb), HdrTransfer.Hlg).hdrLuminance shouldBe blue
  }

  @Test
  fun `a texel's alpha is passed through untouched`() {
    val alphas = listOf(0, QUARTER_ALPHA, HALF_ALPHA, 0xFF)
    val texels = IntArray(alphas.size) { (alphas[it] shl 24) or (MID_GREY and RGB_MASK) }

    HdrTransfer.entries.forEach { transfer ->
      val mapped = media3HdrTexels(texels, transfer).argb
      withClue("$transfer changed an alpha") { mapped.map { it ushr 24 } shouldBe alphas }
    }
  }

  private fun halfCodeStep(code: Int): Float {
    val below = srgbToLinear((code - 0.5f) / MAX_CODE)
    val above = srgbToLinear((code + 0.5f) / MAX_CODE)
    return (above - below) / 2f
  }

  private companion object {
    const val OPAQUE = 0xFF shl 24
    const val RGB_MASK = 0xFFFFFF
    val WHITE = ArgbColor(0xFFFFFFFF)
    const val MID_GREY = 0xFF808080.toInt()
    const val MID_GREEN = 0xFF308020.toInt()
    const val QUARTER_GREY = 0xFF404040.toInt()
    const val THREE_QUARTER_GREY = 0xFFC0C0C0.toInt()
    val BLUE = ArgbColor(0xFF0000FF)
    val COLORS = intArrayOf(WHITE.argb, MID_GREY, MID_GREEN, QUARTER_GREY, THREE_QUARTER_GREY, BLUE.argb)

    const val QUARTER_ALPHA = 0x40
    const val HALF_ALPHA = 0x80
    const val CODES = 256
    const val MAX_CODE = 255f
    val CHANNEL_SHIFTS = intArrayOf(16, 8, 0)
  }
}
