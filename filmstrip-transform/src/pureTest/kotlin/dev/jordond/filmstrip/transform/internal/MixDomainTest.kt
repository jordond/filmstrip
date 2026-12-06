package dev.jordond.filmstrip.transform.internal

import io.kotest.matchers.ints.shouldBeLessThanOrEqual
import io.kotest.matchers.shouldBe
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.test.Test

class MixDomainTest {
  private val shares = listOf(1.0 / 3.0, 1.0 / 7.0, 5.0 / 7.0)

  private fun ycc(rgb: IntArray): IntArray {
    val r = rgb[0] / FULL
    val g = rgb[1] / FULL
    val b = rgb[2] / FULL
    val y = KR * r + KG * g + KB * b
    return intArrayOf(
      (LUMA_BLACK + LUMA_SPAN * y).roundToInt(),
      (CHROMA_MID + CHROMA_SPAN * (b - y) / (2 * (1 - KB))).roundToInt(),
      (CHROMA_MID + CHROMA_SPAN * (r - y) / (2 * (1 - KR))).roundToInt(),
    )
  }

  private fun mixThenConvert(
    from: IntArray,
    to: IntArray,
    share: Double,
  ): IntArray = ycc(IntArray(3) { dissolvedCode(from[it], to[it], share) })

  private fun convertThenMix(
    from: IntArray,
    to: IntArray,
    share: Double,
  ): IntArray {
    val start = ycc(from)
    val end = ycc(to)
    return IntArray(3) { dissolvedCode(start[it], end[it], share) }
  }

  private fun gap(
    from: IntArray,
    to: IntArray,
    share: Double,
  ): Int {
    val left = mixThenConvert(from, to, share)
    val right = convertThenMix(from, to, share)
    return (0 until 3).maxOf { abs(left[it] - right[it]) }
  }

  @Test
  fun everyGreyPairMixesWithinTheLimit() {
    shares.forEach { share ->
      (0..255).forEach { from ->
        (0..255).forEach { to ->
          gap(intArrayOf(from, from, from), intArrayOf(to, to, to), share) shouldBeLessThanOrEqual MIX_DOMAIN_CODES
        }
      }
    }
  }

  @Test
  fun aSpreadOfColoursMixesWithinTheLimitAndNotAlwaysEqually() {
    val codes = (0..255 step 17)
    val colours = codes.flatMap { r -> codes.flatMap { g -> codes.map { b -> intArrayOf(r, g, b) } } }
    var widest = 0
    var different = 0
    shares.forEach { share ->
      colours.forEach { from ->
        colours.filterIndexed { index, _ -> index % 9 == 0 }.forEach { to ->
          val distance = gap(from, to, share)
          widest = maxOf(widest, distance)
          if (distance > 0) different++
        }
      }
    }

    widest shouldBeLessThanOrEqual MIX_DOMAIN_CODES
    (different > 0) shouldBe true
  }

  private companion object {
    const val FULL = 255.0
    const val KR = 0.2126
    const val KG = 0.7152
    const val KB = 0.0722
    const val LUMA_BLACK = 16.0
    const val LUMA_SPAN = 219.0
    const val CHROMA_MID = 128.0
    const val CHROMA_SPAN = 224.0
  }
}
