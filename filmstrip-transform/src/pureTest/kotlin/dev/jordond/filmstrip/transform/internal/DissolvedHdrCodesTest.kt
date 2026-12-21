package dev.jordond.filmstrip.transform.internal

import dev.jordond.filmstrip.color.ArgbColor
import dev.jordond.filmstrip.color.authoredHdrNits
import dev.jordond.filmstrip.color.nitsFromSignal
import dev.jordond.filmstrip.color.signalFromNits
import dev.jordond.filmstrip.color.signalFromTenBitCodes
import dev.jordond.filmstrip.color.tenBitCodesFromSignal
import dev.jordond.filmstrip.media.HdrTransfer
import dev.jordond.filmstrip.test.AuthoredColors
import dev.jordond.filmstrip.test.OverlayPixels
import io.kotest.assertions.withClue
import io.kotest.matchers.ints.shouldBeGreaterThan
import io.kotest.matchers.shouldBe
import kotlin.math.abs
import kotlin.test.Test

class DissolvedHdrCodesTest {
  private val pairs =
    listOf(
      AuthoredColors.MID_GREY to ArgbColor.White,
      AuthoredColors.MID_GREEN to AuthoredColors.MID_GREY,
      ArgbColor.Black to AuthoredColors.MID_GREEN,
    )

  @Test
  fun aThirdAndAHalfOnPqAreTheOverlayLightMixOfTheTwoSides() = assertMatchesOverlayLight(HdrTransfer.Pq)

  @Test
  fun aThirdAndAHalfOnHlgAreTheOverlayLightMixOfTheTwoSides() = assertMatchesOverlayLight(HdrTransfer.Hlg)

  @Test
  fun theEndsAreEachSideAlone() =
    HdrTransfer.entries.forEach { transfer ->
      pairs.forEach { (earlier, later) ->
        val from = codesOf(earlier, transfer)
        val to = codesOf(later, transfer)
        withClue("$transfer $earlier to $later") {
          dissolvedHdrCodes(from, to, 0.0, transfer).toList() shouldBe from.toList()
          dissolvedHdrCodes(from, to, 1.0, transfer).toList() shouldBe to.toList()
        }
      }
    }

  @Test
  fun theMiddleIsNotTheSignalMix() =
    HdrTransfer.entries.forEach { transfer ->
      val from = codesOf(AuthoredColors.MID_GREY, transfer)
      val to = codesOf(ArgbColor.White, transfer)
      val signalMix = from.indices.map { dissolvedCode(from[it], to[it], HALF) }
      val light = dissolvedHdrCodes(from, to, HALF, transfer)
      withClue("$transfer light ${light.toList()} signal $signalMix") {
        light.indices.maxOf { abs(light[it] - signalMix[it]) } shouldBeGreaterThan 2
      }
    }

  private fun assertMatchesOverlayLight(transfer: HdrTransfer) =
    listOf(THIRD, HALF).forEach { progress ->
      pairs.forEach { (earlier, later) ->
        val from = codesOf(earlier, transfer)
        val to = codesOf(later, transfer)
        val under = transfer.nitsFromSignal(signalFromTenBitCodes(from[0], from[1], from[2]))
        val over = transfer.nitsFromSignal(signalFromTenBitCodes(to[0], to[1], to[2]))
        val expected =
          tenBitCodesFromSignal(transfer.signalFromNits(OverlayPixels.hdrSourceOver(under, over, progress.toFloat())))
        withClue("$transfer $earlier to $later at $progress") {
          dissolvedHdrCodes(from, to, progress, transfer).toList() shouldBe expected.toList()
        }
      }
    }

  private fun codesOf(
    color: ArgbColor,
    transfer: HdrTransfer,
  ): IntArray = tenBitCodesFromSignal(transfer.signalFromNits(authoredHdrNits(color)))

  private companion object {
    const val THIRD = 1.0 / 3.0
    const val HALF = 0.5
  }
}
