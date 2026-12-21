package dev.jordond.filmstrip.effects.overlay

import dev.jordond.filmstrip.effect.DegradationReason
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.ImageSource
import dev.jordond.filmstrip.picture.PictureOrientation
import dev.jordond.filmstrip.picture.orientedSamples
import dev.jordond.filmstrip.test.OrientedPictures
import io.kotest.assertions.withClue
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.coroutines.test.runTest
import kotlin.test.Test

class WebStillRasterTest {
  @Test
  fun everyTagIsLaidOutTheWayCoreOrientsIt() =
    runTest {
      val stored = OrientedPictures.samples()
      for (orientation in PictureOrientation.entries) {
        val image = ImageSource.ofBytes(OrientedPictures.taggedPng(OrientedPictures.png(), orientation.exif))

        val drawn = stillRaster(image, MAX_SIDE).shouldBeInstanceOf<StillRaster.Drawn>()

        withClue("$orientation") {
          drawn.orientation shouldBe PictureOrientation.Normal
          drawn.size shouldBe orientation.orientedSize(OrientedPictures.SIZE)
          drawn.limits.shouldBeEmpty()
          drawn.argb() shouldBe orientedSamples(orientation, stored, OrientedPictures.SIZE)
        }
      }
    }

  @Test
  fun aPictureDecodedByTheBrowserKeepsItsOrientationAndIsNotReadBack() =
    runTest {
      for (orientation in PictureOrientation.entries) {
        val image = ImageSource.ofBytes(OrientedPictures.taggedPng(OrientedPictures.png(), orientation.exif))

        val drawn = stillRaster(image, FITTED_SIDE).shouldBeInstanceOf<StillRaster.Drawn>()

        withClue("$orientation") {
          drawn.orientation shouldBe orientation
          drawn.pixels.shouldBeInstanceOf<StillPixels.Bitmap>()
          drawn.size shouldBe FITTED
          drawn.release()
        }
      }
    }

  @Test
  fun aPictureOverTheTextureSideIsDecodedSmallerAndReportsTheClamp() =
    runTest {
      val image = ImageSource.ofBytes(OrientedPictures.png())

      val drawn = stillRaster(image, CLAMP).shouldBeInstanceOf<StillRaster.Drawn>()

      drawn.size shouldBe Size(CLAMP, CLAMP * OrientedPictures.SIZE.height / OrientedPictures.SIZE.width)
      drawn.limits.single().reason shouldBe DegradationReason.ResolutionClamped
    }

  @Test
  fun aPictureTheDecodeCannotShrinkIsRefusedByName() =
    runTest {
      val image = ImageSource.ofBytes(OrientedPictures.png())

      stillRaster(image, TOO_SMALL).shouldBeInstanceOf<StillRaster.Refused>()
    }

  @Test
  fun aHostileHeaderIsRefusedByNameWhetherOrNotAFitIsAsked() =
    runTest {
      val hostile = ImageSource.ofBytes(pngHeader(HOSTILE_SIDE, HOSTILE_SIDE))

      for (side in listOf(MAX_SIDE, FITTED_SIDE)) {
        val refused = stillRaster(hostile, side).shouldBeInstanceOf<StillRaster.Refused>()

        withClue("side $side") { refused.message shouldContain "$HOSTILE_SIDE by $HOSTILE_SIDE" }
      }
    }

  private fun pngHeader(
    width: Int,
    height: Int,
  ): ByteArray {
    val chunk = ByteArray(IHDR_TYPE_AND_DATA)
    "IHDR".forEachIndexed { at, letter -> chunk[at] = letter.code.toByte() }
    for (at in 0 until 4) {
      chunk[4 + at] = (width ushr (24 - 8 * at)).toByte()
      chunk[8 + at] = (height ushr (24 - 8 * at)).toByte()
    }
    chunk[12] = 8
    chunk[13] = 6
    val crc = crc32(chunk)
    val signature = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)
    val length = byteArrayOf(0, 0, 0, 13)
    val checksum = ByteArray(4) { (crc ushr (24 - 8 * it)).toByte() }
    return signature + length + chunk + checksum
  }

  private fun crc32(bytes: ByteArray): Int {
    var crc = -1
    for (byte in bytes) {
      crc = crc xor (byte.toInt() and 0xFF)
      repeat(8) { crc = if (crc and 1 != 0) (crc ushr 1) xor CRC_POLYNOMIAL else crc ushr 1 }
    }
    return crc.inv()
  }

  private fun StillRaster.Drawn.argb(): IntArray {
    val codes = pixels.shouldBeInstanceOf<StillPixels.Codes>().rgba
    return IntArray(size.width * size.height) { texel ->
      val at = texel * 4
      ((codes[at + 3].toInt() and 0xFF) shl 24) or ((codes[at].toInt() and 0xFF) shl 16) or
        ((codes[at + 1].toInt() and 0xFF) shl 8) or (codes[at + 2].toInt() and 0xFF)
    }
  }

  private companion object {
    const val MAX_SIDE = 4096
    const val CLAMP = 3
    const val FITTED_SIDE = 5
    val FITTED = Size(5, 3)
    const val TOO_SMALL = 0
    const val HOSTILE_SIDE = 60_000
    const val IHDR_TYPE_AND_DATA = 17
    const val CRC_POLYNOMIAL = 0xEDB88320.toInt()
  }
}
