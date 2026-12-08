package dev.jordond.filmstrip.picture

import io.kotest.matchers.shouldBe
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertFailsWith

class ChromaUpsampleTest {
  @Test
  fun aTenBitRampTakesNineThreeThreeAndOneOverSixteenInTheMiddle() {
    val plane = IntArray(4 * 4) { (it % 4) * 64 + (it / 4) * 256 }
    val full = upsampledChroma(plane, 4, 4, 8, 8)

    val texel = full[3 * 8 + 3]
    val expected = (9 * plane[1 * 4 + 1] + 3 * plane[1 * 4 + 2] + 3 * plane[2 * 4 + 1] + plane[2 * 4 + 2]) / 16.0

    (abs(texel - expected) <= 1.0) shouldBe true
  }

  @Test
  fun everyInteriorTexelOfAnImpulsePlaneTakesItsFourNearestSamples() {
    val plane = IntArray(5 * 5)
    plane[2 * 5 + 2] = 1600
    plane[1 * 5 + 3] = 800
    val full = upsampledChroma(plane, 5, 5, 10, 10)

    for (y in 1 until 9) {
      for (x in 1 until 9) {
        val nearX = x / 2
        val nearY = y / 2
        val otherX = if (x % 2 == 0) nearX - 1 else nearX + 1
        val otherY = if (y % 2 == 0) nearY - 1 else nearY + 1
        val expected =
          (
            9 * plane[nearY * 5 + nearX] + 3 * plane[nearY * 5 + otherX] + 3 * plane[otherY * 5 + nearX] +
              plane[otherY * 5 + otherX]
          ) / 16.0
        (abs(full[y * 10 + x] - expected) <= 2.0) shouldBe true
      }
    }
  }

  @Test
  fun aFlatPlaneStaysFlatAtEveryDepth() {
    for (depth in listOf(8, 10, 12, 16)) {
      val level = (1 shl depth) - 3
      upsampledChroma(IntArray(3 * 2) { level }, 3, 2, 5, 3).toList() shouldBe List(5 * 3) { level }
    }
  }

  @Test
  fun aPlaneAsTallAsThePictureIsStretchedAcrossOnly() {
    val full = upsampledChroma(intArrayOf(0, 400, 800, 1200), 2, 2, 4, 2)

    full.toList() shouldBe listOf(0, 100, 300, 400, 800, 900, 1100, 1200)
  }

  @Test
  fun aPlaneThatIsTheWholePictureComesBackAsItIs() {
    val plane = IntArray(12) { it * 7 }

    upsampledChroma(plane, 4, 3, 4, 3).toList() shouldBe plane.toList()
  }

  @Test
  fun anOddPictureEndsOnTheKernelsLastTexel() {
    val full = upsampledChroma(intArrayOf(100, 200, 300, 400, 500, 600), 3, 2, 5, 3)

    full.size shouldBe 15
    full[4] shouldBe 275
  }

  @Test
  fun aPlaneThatIsNotASizeOfThePictureIsRefused() {
    assertFailsWith<IllegalArgumentException> { upsampledChroma(IntArray(6), 3, 2, 8, 4) }
    assertFailsWith<IllegalArgumentException> { upsampledChroma(IntArray(5), 2, 2, 4, 4) }
  }
}
