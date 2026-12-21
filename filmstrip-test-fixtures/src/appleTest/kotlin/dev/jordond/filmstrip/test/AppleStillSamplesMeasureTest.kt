package dev.jordond.filmstrip.test

import dev.jordond.filmstrip.picture.heif.heifWithExplicitCodestreamColor
import io.kotest.assertions.withClue
import io.kotest.matchers.shouldBe
import kotlin.math.abs
import kotlin.test.Test

class AppleStillSamplesMeasureTest {
  private val heics =
    ColorPictures.HEICS_WITH_SIGNAL_VARIANTS + AppleStillSamples.BT709_MATRIX_OTHER_PRIMARIES +
      ColorPictures.HEIC_NCLX_BT709_FULL_EDGE_CHROMA

  @Test
  fun everyHeicDecodesToExactlyTheWholeCodesMeasuredForIt() {
    val misses =
      heics.flatMap { heic ->
        listOfNotNull(
          imageIoMiss("$heic", heifWithExplicitCodestreamColor(heic.bytes()).handed) {
            measured(heic, asWritten = false, it)
          },
          imageIoMiss("$heic grid", heifWithExplicitCodestreamColor(heic.gridBytes()).handed) {
            measured(heic, asWritten = false, it)
          },
          imageIoMiss("$heic as written", heic.bytes()) { measured(heic, asWritten = true, it) },
        )
      }

    withClue("Measured decode misses on ${osBuild()}:\n" + misses.joinToString("\n")) { misses.isEmpty() shouldBe true }
  }

  @Test
  fun wholeCodeDriftIsTheMostAMeasuredMacOsHeicDecodeSitsOffTheUnroundedReading() {
    val drifts =
      heics.flatMap { heic ->
        listOf(false, true).map { asWritten ->
          val decode = AppleStillSamples.heicDecode(heic, asWritten)
          val reading = AppleStillSamples.unroundedReading(decode)
          val codes = macOsCodes(decode)
          codes.indices.maxOf { abs(codes[it] - reading[it]) }
        }
      }
    val most = drifts.max()

    withClue("the most a measured decode sits off the unrounded reading is $most codes") {
      (most <= AppleStillSamples.WHOLE_CODE_DRIFT && most > AppleStillSamples.WHOLE_CODE_DRIFT - DRIFT_STEP) shouldBe
        true
    }
  }

  private fun measured(
    heic: HeicPicture,
    asWritten: Boolean,
    read: ShortArray,
  ): List<ShortArray> {
    val platform = ApplePlatform.current()
    val decodes =
      if (asWritten) {
        AppleStillSamples.asWritten(heic, read, platform)
      } else {
        AppleStillSamples.of(heic, read, platform)
      }
    if (platform != ApplePlatform.MacOs) return decodes
    return listOf(AppleStillSamples.wholeCodeTexel(macOsCodes(AppleStillSamples.heicDecode(heic, asWritten))))
  }

  private fun macOsCodes(decode: AppleStillSamples.HeicDecode): IntArray {
    val (y, cb, cr) = decode.ycbcr
    val color = decode.color
    return WHOLE_CODES_OFF_ROUNDED[WholeCodeDecode(decode.ycbcr, color.matrix, decode.full)]
      ?: ycbcrToRgb(y, cb, cr, color.matrix, color.primaries, color.transfer, decode.full)
  }

  private data class WholeCodeDecode(
    val ycbcr: List<Int>,
    val matrix: Int,
    val full: Boolean,
  )

  private companion object {
    const val BT709 = 1

    const val DRIFT_STEP = 0.01

    val WHOLE_CODES_OFF_ROUNDED: Map<WholeCodeDecode, IntArray> =
      mapOf(
        WholeCodeDecode(ColorPictures.FLAT_YCBCR, BT709, true) to intArrayOf(203, 112, 69),
        WholeCodeDecode(ColorPictures.HEIC_NCLX_BT709_FULL_EDGE_CHROMA.ycbcr, BT709, true) to intArrayOf(13, 7, 251),
      )
  }
}
