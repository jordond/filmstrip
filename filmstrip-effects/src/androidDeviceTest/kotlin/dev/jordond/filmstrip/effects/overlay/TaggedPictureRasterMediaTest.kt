package dev.jordond.filmstrip.effects.overlay

import android.graphics.Bitmap
import dev.jordond.filmstrip.color.pictureLight
import dev.jordond.filmstrip.color.pictureSrgbCodes
import dev.jordond.filmstrip.color.srgbToLinear
import dev.jordond.filmstrip.effects.media3WorkingLight
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.HdrTransfer
import dev.jordond.filmstrip.media.ImageSource
import dev.jordond.filmstrip.picture.pictureColor
import dev.jordond.filmstrip.test.ColorPictures
import dev.jordond.filmstrip.test.IccPictures
import io.kotest.assertions.withClue
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import kotlin.math.abs
import kotlin.test.Test

class TaggedPictureRasterMediaTest {
  @Test
  fun everyTaggedPictureRastersOntoItsPictureLightOnEveryHdrTransfer() {
    val misses =
      pictures().flatMap { picture ->
        val decoded = picture.decoded
        HdrTransfer.entries.mapNotNull { transfer ->
          val raster = decoded.bitmap.rasterFor(transfer, decoded.color)
          val expected = media3WorkingLight(picture.light.copyOf(RGB), transfer)
          val texel = raster.bitmap.getPixel(1, 1)
          val off =
            CHANNEL_SHIFTS.indices.maxOf { channel ->
              val code = (texel ushr CHANNEL_SHIFTS[channel]) and BYTE
              val read = raster.hdrLuminance * srgbToLinear(code / MAX_CODE)
              abs(read - expected[channel]) / (raster.hdrLuminance * halfCodeStep(code))
            }
          "${picture.name} on $transfer sits $off half code steps off its light".takeIf { off > 1f }
        }
      }

    withClue(misses.joinToString("\n")) { misses.isEmpty() shouldBe true }
  }

  @Test
  fun everyTaggedPictureRastersOntoItsSrgbCodesOnAnSdrFrame() {
    val misses =
      pictures().mapNotNull { picture ->
        val raster = picture.decoded.bitmap.rasterFor(transfer = null, picture.decoded.color)
        val read = raster.bitmap.getPixel(1, 1)
        "${picture.name} wrote ${read.hex()} where core gives ${picture.srgb.hex()}".takeIf { read != picture.srgb }
      }

    withClue(misses.joinToString("\n")) { misses.isEmpty() shouldBe true }
  }

  private fun pictures(): List<Picture> =
    IccPictures.ALL.map { eightBit(it.name, it.texel, it.pngOf(SIDE)) } +
      ColorPictures.PNGS.map { eightBit(it.name, it.texel, it.pngOf(SIDE)) } +
      ColorPictures.HDR_PNGS.map { tagged ->
        val png = tagged.pngOf(SIDE)
        val decoded = decode(tagged.name, png)
        val color = pictureColor(png)
        val samples = decoded.bitmap.firstSamples()
        Picture(tagged.name, decoded, pictureLight(color, samples), pictureSrgbCodes(color, samples)[0])
      }

  private fun eightBit(
    name: String,
    texel: Int,
    png: ByteArray,
  ): Picture {
    val color = pictureColor(png)
    val texels = intArrayOf(texel)
    return Picture(name, decode(name, png), pictureLight(color, texels), pictureSrgbCodes(color, texels)[0])
  }

  private fun decode(
    name: String,
    png: ByteArray,
  ): DecodedPicture = withClue(name) { ImageSource.ofBytes(png).decode(context = null).shouldNotBeNull() }

  private fun Bitmap.firstSamples(): ShortArray {
    if (config != Bitmap.Config.RGBA_F16) {
      val argb = getPixel(0, 0)
      return ShortArray(RGBA) { (((argb ushr SAMPLE_SHIFTS[it]) and BYTE) * EIGHT_TO_SIXTEEN).toShort() }
    }
    return checkNotNull(wideSamples()).copyOf(RGBA)
  }

  private class Picture(
    val name: String,
    val decoded: DecodedPicture,
    val light: FloatArray,
    val srgb: Int,
  )

  private fun halfCodeStep(code: Int): Float {
    val below = srgbToLinear((code - 0.5f) / MAX_CODE)
    val above = srgbToLinear((code + 0.5f) / MAX_CODE)
    return (above - below) / 2f
  }

  private companion object {
    val SIDE = Size(4, 4)
    const val RGB = 3
    const val RGBA = 4
    const val EIGHT_TO_SIXTEEN = 257
    val SAMPLE_SHIFTS = intArrayOf(16, 8, 0, 24)
    const val BYTE = 0xFF
    const val MAX_CODE = 255f
    val CHANNEL_SHIFTS = intArrayOf(16, 8, 0)
  }
}
