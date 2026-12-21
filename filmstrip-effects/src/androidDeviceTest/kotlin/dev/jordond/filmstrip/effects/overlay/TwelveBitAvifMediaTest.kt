package dev.jordond.filmstrip.effects.overlay

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ColorSpace
import android.os.Build
import dev.jordond.filmstrip.media.ImageSource
import dev.jordond.filmstrip.test.AvifColorPictures
import dev.jordond.filmstrip.test.CicpTag
import dev.jordond.filmstrip.test.ycbcrToRgb
import io.kotest.assertions.withClue
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import org.junit.Assume.assumeTrue
import kotlin.math.abs
import kotlin.test.Test

class TwelveBitAvifMediaTest {
  @Test
  fun offApi36ATwelveBitAvifIsRefusedByName() {
    assumeAvifDecodes()
    assumeTrue("Android's AVIF decoder draws a twelve-bit AVIF on API 36", Build.VERSION.SDK_INT != TWELVE_BIT_API)

    for (matrix in MATRICES) {
      val picture = ImageSource.ofBytes(twelveBit(matrix, true)).read(context = null)

      withClue("matrix $matrix") {
        picture.shouldBeInstanceOf<RefusedPicture>().reason shouldBe DecoderRefusal.AvifTwelveBit.message
      }
    }
  }

  @Test
  fun onApi31To34TheDecoderHandsBackNoFrame() {
    assumeAvifDecodes()
    assumeTrue("This test pins API 31 to 34's AVIF decoder", Build.VERSION.SDK_INT < WRONG_COLOR_APIS.first())
    val file = twelveBit(BT709, true)

    BitmapFactory.decodeByteArray(file, 0, file.size).shouldBeNull()
  }

  @Test
  fun onApi35AndApi37TheDecoderHandsBackColorsNoMatrixGives() {
    assumeTrue("This test pins API 35 and 37's AVIF decoder", Build.VERSION.SDK_INT in WRONG_COLOR_APIS)

    for (matrix in listOf(BT709, BT601, BT2020)) {
      for (full in listOf(true, false)) {
        val file = twelveBit(matrix, full)
        val decoded =
          withClue("matrix $matrix full $full") {
            BitmapFactory.decodeByteArray(file, 0, file.size).shouldNotBeNull()
          }
        val codes = decoded.centreCodes()

        withClue("matrix $matrix full $full decoded $codes") {
          LANDINGS.none { (m, f) -> codes.near(want(m, f)) } shouldBe true
        }
      }
    }
  }

  @Test
  fun onApi36ATwelveBitAvifLandsAsAnEightBitOneAndReportsTheCut() {
    assumeTrue("Android's AVIF decoder draws a twelve-bit AVIF on API 36", Build.VERSION.SDK_INT == TWELVE_BIT_API)
    val misses =
      MATRICES.flatMap { matrix ->
        listOf(true, false).mapNotNull { full ->
          val file = twelveBit(matrix, full)
          miss("matrix $matrix full $full", file, file.ownConversion())
        }
      }

    withClue(misses.joinToString("\n")) { misses.isEmpty() shouldBe true }
  }

  @Test
  fun onApi36TheDecoderHandsBackNoHalfFloatFrame() {
    assumeTrue("This test pins API 36's AVIF decoder", Build.VERSION.SDK_INT == TWELVE_BIT_API)
    val file = twelveBit(BT709, true)
    val options =
      BitmapFactory.Options().apply {
        inPreferredConfig = Bitmap.Config.RGBA_F16
        inPreferredColorSpace = ColorSpace.get(ColorSpace.Named.EXTENDED_SRGB)
      }

    BitmapFactory.decodeByteArray(file, 0, file.size, options).shouldBeNull()
  }

  private fun miss(
    what: String,
    file: ByteArray,
    conversion: DecoderConversion?,
  ): String? {
    if (conversion.refused) return file.refusalMiss(what, conversion)
    checkNotNull(conversion)
    val picture = ImageSource.ofBytes(file).read(context = null)
    if (picture !is DecodedPicture) return "$what came to $picture"
    val limits = conversion.limits + DecoderLimit.AvifTwelveBitCut
    if (picture.limits != limits) return "$what reported ${picture.limits} where it should report $limits"
    if (picture.bitmap.config != Bitmap.Config.ARGB_8888) return "$what decoded into ${picture.bitmap.config}"
    val codes = picture.bitmap.centreCodes()
    val want = want(conversion.matrix, conversion.fullRange)
    return if (codes.near(want)) null else "$what decoded $codes where its YCbCr gives ${want.toList()}"
  }

  private fun twelveBit(
    matrix: Int,
    full: Boolean,
  ): ByteArray = AvifColorPictures.twelveBit(CicpTag(BT709, SRGB_TRANSFER, matrix, full)).bytes()

  private fun want(
    matrix: Int,
    full: Boolean,
  ): IntArray {
    val (y, cb, cr) = AvifColorPictures.TWELVE_BIT_YCBCR
    return ycbcrToRgb(y, cb, cr, matrix, BT709, SRGB_TRANSFER, full, bitDepth = TWELVE_BITS)
  }

  private fun List<Float>.near(want: IntArray): Boolean = indices.all { abs(this[it] - want[it]) <= ONE_CODE }

  private fun Bitmap.centreCodes(): List<Float> {
    val read = getColor(width / 2, height / 2)
    return (0 until RGB).map { read.getComponent(it) * MAX_CODE }
  }

  private fun assumeAvifDecodes() {
    assumeTrue("Android decodes AVIF from API 31", Build.VERSION.SDK_INT >= Build.VERSION_CODES.S)
  }

  private companion object {
    const val BT709 = 1
    const val FCC = 4
    const val BT601 = 6
    const val SMPTE_240 = 7
    const val YCGCO = 8
    const val BT2020 = 9
    const val BT2020_CONSTANT = 10
    const val SRGB_TRANSFER = 13
    const val TWELVE_BITS = 12
    const val RGB = 3
    const val MAX_CODE = 255f
    const val ONE_CODE = 1f
    val WRONG_COLOR_APIS = listOf(35, 37)
    const val TWELVE_BIT_API = 36
    val MATRICES = listOf(BT709, FCC, BT601, SMPTE_240, YCGCO, BT2020, BT2020_CONSTANT)
    val LANDINGS = listOf(BT601, BT709, BT2020).flatMap { listOf(it to true, it to false) }
  }
}
