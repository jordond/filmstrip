package dev.jordond.filmstrip.transform.internal

import dev.jordond.filmstrip.color.authoredHdrNits
import dev.jordond.filmstrip.color.signalFromNits
import dev.jordond.filmstrip.color.tenBitCodesFromSignal
import dev.jordond.filmstrip.media.HdrTransfer
import dev.jordond.filmstrip.test.AuthoredColors
import dev.jordond.filmstrip.test.HdrOverlayCells
import dev.jordond.filmstrip.test.HdrOverlayCells.BLACK
import dev.jordond.filmstrip.test.HdrOverlayCells.Cell
import dev.jordond.filmstrip.test.HdrOverlayCells.WHITE
import io.kotest.assertions.withClue
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.floats.plusOrMinus
import io.kotest.matchers.shouldBe
import kotlin.math.abs
import kotlin.test.Test

class HdrOverlayCellsTest {
  @Test
  fun `the smallest wrong blend miss is green over grey at a quarter blended on PQ in sRGB`() {
    val misses =
      HdrTransfer.entries.flatMap { transfer ->
        HdrOverlayCells.BLENDS.flatMap { cell ->
          val rule = cell.codes(transfer)
          listOf(rule.missFrom(cell.signalBlendCodes(transfer)), rule.missFrom(cell.srgbBlendCodes(transfer)))
        }
      }
    val closest = Cell(AuthoredColors.MID_GREEN, AuthoredColors.MID_GREY, QUARTER)

    HdrOverlayCells.BLENDS shouldContain closest
    HdrOverlayCells.SMALLEST_WRONG_BLEND_MISS shouldBe misses.min()
    HdrOverlayCells.SMALLEST_WRONG_BLEND_MISS shouldBe
      closest.codes(HdrTransfer.Pq).missFrom(closest.srgbBlendCodes(HdrTransfer.Pq))
  }

  @Test
  fun `the widest blend tolerance is the largest whole code whose double is below the smallest miss`() {
    val bound = HdrOverlayCells.MAX_BLEND_TOLERANCE
    val miss = HdrOverlayCells.SMALLEST_WRONG_BLEND_MISS

    withClue("twice $bound codes reaches the smallest miss of $miss") { (2 * bound < miss).shouldBeTrue() }
    withClue("a bound of ${bound + 1} codes still sits clear of a miss of $miss") {
      (2 * (bound + 1) >= miss).shouldBeTrue()
    }
  }

  @Test
  fun `white over black at half lands on half the signal and on mid grey for the wrong blends`() {
    val cell = Cell(WHITE, BLACK, HALF)
    val white = authoredHdrNits(WHITE)

    HdrTransfer.entries.forEach { transfer ->
      val halfSignal = transfer.signalFromNits(white).map { it * HALF }
      val signalBlend = transfer.signalFromNits(cell.signalBlendNits(transfer))

      halfSignal.indices.forEach {
        withClue("$transfer") {
          signalBlend[it] shouldBe (halfSignal[it] plusOrMinus SIGNAL_EPSILON)
        }
      }
      cell.signalBlendCodes(transfer) shouldBe tenBitCodesFromSignal(halfSignal.toFloatArray())
    }
    cell.srgbBlendNits() shouldBe authoredHdrNits(AuthoredColors.MID_GREY)
  }

  @Test
  fun `the HLG scene light blend misses a wrong blend by more than twice the widest blend tolerance`() {
    HdrOverlayCells.BLENDS.forEach { cell ->
      val sceneLight = tenBitCodesFromSignal(cell.hlgSceneLightSignal())
      val signalMiss = sceneLight.missFrom(cell.signalBlendCodes(HdrTransfer.Hlg))
      val srgbMiss = sceneLight.missFrom(cell.srgbBlendCodes(HdrTransfer.Hlg))

      withClue(
        "HLG scene light $cell misses a wrong blend by only ${minOf(signalMiss, srgbMiss)} codes " +
          "(signal $signalMiss, sRGB $srgbMiss)",
      ) {
        (
          minOf(signalMiss, srgbMiss) >
            2 * HdrOverlayCells.MAX_BLEND_TOLERANCE
        ).shouldBeTrue()
      }
    }
  }

  @Test
  fun `white over grey and the black cells sit clear of display light in HLG scene light`() {
    val clear = HdrOverlayCells.BLENDS.filter { it.overlay == WHITE || it.background == BLACK }
    clear.any { it.background == AuthoredColors.MID_GREY }.shouldBeTrue()
    clear.any { it.background == BLACK }.shouldBeTrue()

    clear.forEach { cell ->
      val gap = cell.hlgSceneLightGap()
      withClue("HLG $cell lands only $gap codes from display light in scene light") {
        (gap > 2 * HdrOverlayCells.MAX_BLEND_TOLERANCE).shouldBeTrue()
      }
    }
  }

  @Test
  fun `green over grey sits within the blend bound of display light in HLG scene light`() {
    val green = HdrOverlayCells.BLENDS.filter { it.overlay == AuthoredColors.MID_GREEN }
    green.isNotEmpty().shouldBeTrue()

    green.forEach { cell ->
      val gap = cell.hlgSceneLightGap()
      withClue("HLG $cell lands $gap codes from display light in scene light") {
        (gap <= HdrOverlayCells.MAX_BLEND_TOLERANCE).shouldBeTrue()
      }
    }
  }

  private fun Cell.hlgSceneLightGap(): Int =
    tenBitCodesFromSignal(hlgSceneLightSignal()).missFrom(codes(HdrTransfer.Hlg))

  private fun IntArray.missFrom(other: IntArray): Int = indices.maxOf { abs(this[it] - other[it]) }

  private companion object {
    const val HALF = 0.5f
    const val QUARTER = 0.25f
    const val SIGNAL_EPSILON = 1e-4f
  }
}
