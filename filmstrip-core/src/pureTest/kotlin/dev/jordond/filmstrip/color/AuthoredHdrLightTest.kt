package dev.jordond.filmstrip.color

import dev.jordond.filmstrip.media.HdrTransfer
import io.kotest.assertions.withClue
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.shouldBe
import kotlin.math.abs
import kotlin.math.pow
import kotlin.test.Test

class AuthoredHdrLightTest {
  @Test
  fun `white lands on reference white rather than on the format peak`() {
    val white = authoredHdrNits(WHITE)

    white.forEach { channel -> channel shouldBeNear HDR_REFERENCE_WHITE_NITS }
  }

  @Test
  fun `black is black whatever the transfer function`() {
    val black = authoredHdrNits(BLACK)

    black.forEach { channel -> channel shouldBeNear 0f }
    HdrTransfer.Pq.signalFromNits(black).forEach { it shouldBeNear 0f }
    HdrTransfer.Hlg.signalFromNits(black).forEach { it shouldBeNear 0f }
  }

  @Test
  fun `an HLG reference white is the seventy five percent signal broadcast practice puts it at`() {
    HdrTransfer.Hlg.signalFromNits(authoredHdrNits(WHITE)).forEach { it shouldBeNear 0.75f }
  }

  @Test
  fun `a PQ reference white is the code value the transfer function defines for it`() {
    HdrTransfer.Pq.signalFromNits(authoredHdrNits(WHITE)).forEach { it shouldBeNear 0.580689f }
  }

  @Test
  fun `a mid grey is darker than half of white because the ramp is not linear`() {
    val grey = authoredHdrNits(MID_GREY)

    grey[0] shouldBeNear 43.8197f
    withClue("a mid grey came out at or above half of white") {
      (grey[0] < HDR_REFERENCE_WHITE_NITS / 2f).shouldBeTrue()
    }
  }

  @Test
  fun `a saturated red gains the green and blue that a wider gamut spreads it over`() {
    val red = authoredHdrNits(RED)

    red[0] shouldBeNear 127.363f
    red[1] shouldBeNear 14.0268f
    red[2] shouldBeNear 3.3275f
  }

  @Test
  fun `the HLG transfer is driven by luminance rather than by each channel alone`() {
    val red = authoredHdrNits(RED)
    val scene = hlgSceneFromNits(red)

    scene[0] shouldBeNear 0.21504f

    val perChannel = (red[0] / HLG_NOMINAL_PEAK_NITS).toDouble().pow(1.0 / 1.2).toFloat()
    withClue("a per-channel power matched the luminance-driven one, so the transfer is not anchored") {
      (abs(scene[0] - perChannel) > 0.02f).shouldBeTrue()
    }
  }

  @Test
  fun `the two transfer functions disagree about the same color`() {
    val white = authoredHdrNits(WHITE)
    val pq = HdrTransfer.Pq.signalFromNits(white)[0]
    val hlg = HdrTransfer.Hlg.signalFromNits(white)[0]

    withClue("the transfer functions agreed, so one of them is not running") { (abs(pq - hlg) > 0.15f).shouldBeTrue() }
  }

  @Test
  fun `scene light sits below display light because the system gamma has not run yet`() {
    hlgSceneFromNits(authoredHdrNits(WHITE))[0] shouldBeNear 0.264797f
    hlgSceneFromNits(floatArrayOf(HLG_NOMINAL_PEAK_NITS, HLG_NOMINAL_PEAK_NITS, HLG_NOMINAL_PEAK_NITS))[0] shouldBeNear
      1f
  }

  @Test
  fun `HLG scene light and display light round trip on a colored value`() {
    val nits = authoredHdrNits(MID_GREEN)
    val scene = hlgSceneFromNits(nits)

    hlgNitsFromScene(scene).forEachIndexed { channel, value -> value shouldMatch nits[channel] }
    hlgSceneFromNits(hlgNitsFromScene(scene)).forEachIndexed { channel, value -> value shouldMatch scene[channel] }
  }

  @Test
  fun `a grey leaves the scene the way the per channel transfer does`() {
    listOf(0.1f, 0.25f, 0.5f).forEach { level ->
      hlgNitsFromScene(floatArrayOf(level, level, level)).forEach { it shouldMatch hlgDisplayNitsFromScene(level) }
    }
  }

  @Test
  fun `a colored scene leaves through its luminance rather than each channel alone`() {
    val scene = hlgSceneFromNits(authoredHdrNits(MID_GREEN))
    val display = hlgNitsFromScene(scene)
    val perChannel = hlgDisplayNitsFromScene(scene[2])

    withClue("a per-channel power matched the luminance-driven one, so the transfer is not anchored") {
      (abs(display[2] - perChannel) > perChannel * 0.1f).shouldBeTrue()
    }
  }

  @Test
  fun `black scene light is black display light`() {
    hlgNitsFromScene(FloatArray(3)).forEach { it shouldBe 0f }
  }

  @Test
  fun `a packed color lands where its channels do`() {
    listOf(MID_GREY, MID_GREEN, WHITE).forEach { color ->
      val channels =
        authoredHdrNits(
          ((color shr 16) and 0xFF) / 255f,
          ((color shr 8) and 0xFF) / 255f,
          (color and 0xFF) / 255f,
        )

      withClue("0x${color.toUInt().toString(16)}") { authoredHdrNits(color) shouldBe channels }
    }
  }

  @Test
  fun `every eight-bit code decodes to the same light as a single color does`() {
    listOf(16, 8, 0).forEach { shift ->
      val argb = IntArray(256) { code -> (0xFF shl 24) or (code shl shift) }
      val texels = authoredHdrTexels(argb)

      argb.forEachIndexed { index, color ->
        val expected = authoredHdrNits(color)
        repeat(3) { channel ->
          withClue("code $index shifted by $shift, channel $channel") {
            texels[index * 4 + channel] shouldBe expected[channel]
          }
        }
      }
    }
  }

  @Test
  fun `a texel keeps its straight color and its alpha untouched`() {
    val alphas = intArrayOf(0, 128, 255)
    val texels = authoredHdrTexels(IntArray(alphas.size) { (alphas[it] shl 24) or (MID_GREEN and 0xFFFFFF) })
    val color = authoredHdrNits(MID_GREEN)

    alphas.forEachIndexed { index, alpha ->
      withClue("alpha $alpha") { texels[index * 4 + 3] shouldBe (alpha / 255f).stored() }
      repeat(3) { channel -> withClue("alpha $alpha") { texels[index * 4 + channel] shouldBe color[channel] } }
    }
  }

  private fun Float.stored(): Float = floatArrayOf(this)[0]

  private infix fun Float.shouldMatch(expected: Float) {
    withClue("expected $expected but was $this") { (abs(this - expected) <= abs(expected) * 1e-5f).shouldBeTrue() }
  }

  private infix fun Float.shouldBeNear(expected: Float) {
    val tolerance = if (abs(expected) > 1f) abs(expected) * 1e-3f else 1e-3f
    withClue("expected $expected but was $this") { (abs(this - expected) <= tolerance).shouldBeTrue() }
  }

  private companion object {
    const val WHITE = 0xFFFFFFFF.toInt()
    const val BLACK = 0xFF000000.toInt()
    const val RED = 0xFFFF0000.toInt()

    const val MID_GREY = 0xFF808080.toInt()
    const val MID_GREEN = 0xFF308020.toInt()
  }
}
