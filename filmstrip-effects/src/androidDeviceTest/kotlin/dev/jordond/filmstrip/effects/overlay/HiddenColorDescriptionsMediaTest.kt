package dev.jordond.filmstrip.effects.overlay

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Build
import dev.jordond.filmstrip.color.pictureLight
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.CodecKind
import dev.jordond.filmstrip.media.ImageSource
import dev.jordond.filmstrip.picture.heif.RestatedHeif
import dev.jordond.filmstrip.picture.heif.UnturnedHeif
import dev.jordond.filmstrip.picture.heif.heifWithRestatedColor
import dev.jordond.filmstrip.picture.pictureColor
import dev.jordond.filmstrip.picture.pictureYcbcrCoding
import dev.jordond.filmstrip.test.ColorPictures
import dev.jordond.filmstrip.test.IccPictures
import dev.jordond.filmstrip.test.OverlayPixels
import io.kotest.assertions.withClue
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeSameInstanceAs
import org.junit.Assume.assumeTrue
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.fail

class HiddenColorDescriptionsMediaTest {
  @Test
  fun aDecodeKeepsAHalfCoveredTexelStraight() {
    val picture = ImageSource.ofBytes(OverlayPixels.pngOf(SIDE, SOFT_TEXEL)).decode(context = null).shouldNotBeNull()

    picture.bitmap.getPixel(1, 1).toUInt() shouldBe SOFT_TEXEL.toUInt()
  }

  @Test
  fun everyIccTaggedPngDecodesToItsStoredCodesAndItsColor() {
    for (tagged in IccPictures.ALL) {
      val png = tagged.pngOf(SIDE)
      val picture = withClue("$tagged") { ImageSource.ofBytes(png).decode(context = null).shouldNotBeNull() }

      assertSameLight(png, picture, "$tagged")
      withClue("$tagged was converted") { picture.bitmap.getPixel(1, 1).toUInt() shouldBe tagged.texel.toUInt() }
    }
  }

  @Test
  fun everyColorPngDecodesToItsStoredCodesAndItsColor() {
    for (tagged in ColorPictures.PNGS) {
      val png = tagged.pngOf(SIDE)
      val picture = withClue("$tagged") { ImageSource.ofBytes(png).decode(context = null).shouldNotBeNull() }

      assertSameLight(png, picture, "$tagged")
      withClue("$tagged was converted") { picture.bitmap.getPixel(1, 1).toUInt() shouldBe tagged.texel.toUInt() }
    }
  }

  @Test
  fun aPngWithGammaAndChromaticitiesIsHiddenFromTheDecoder() {
    assertHidden(ColorPictures.GAMMA_DISPLAY_P3.pngOf(SIDE), ColorPictures.TEXEL, "gAMA and cHRM")
  }

  @Test
  fun aCicpPngIsHiddenFromADecoderThatReadsIt() {
    assertHidden(ColorPictures.CICP_DISPLAY_P3.pngOf(SIDE), ColorPictures.TEXEL, "cICP")
  }

  @Test
  fun anAvifNclxIsHiddenFromADecoderThatReadsIt() {
    assumeTrue("Android decodes AVIF from API 31", Build.VERSION.SDK_INT >= Build.VERSION_CODES.S)
    val file = ColorPictures.NCLX_DISPLAY_P3.bytes()

    assertHidden(file, decodeCentre(file.describedAsSrgb()), "AVIF nclx")
  }

  @Test
  fun aSixteenBitPngDecodesToItsSamplesAtSixteenBits() {
    val step =
      if (Build.VERSION.SDK_INT >= PREFERRED_EXTENDED_SRGB_API) HALF_FLOAT_STEP else SIXTEEN_BIT_STEP_BEFORE_API29
    val misses =
      ColorPictures.HDR_PNGS.mapNotNull { tagged ->
        val picture =
          withClue("$tagged") {
            ImageSource.ofBytes(tagged.pngOf(SIDE)).decode(context = null).shouldNotBeNull()
          }

        withClue("$tagged") { picture.bitmap.config shouldBe Bitmap.Config.RGBA_F16 }
        val samples = withClue("$tagged") { checkNotNull(picture.bitmap.wideSamples()) }
        val read = (0 until RGBA).map { samples[it].toInt() and MAX_SAMPLE }
        val off = read.indices.maxOf { abs(read[it] - tagged.texel[it]) }
        "$tagged read $read where it stores ${tagged.texel}, $off off".takeIf { off > step }
      }

    withClue(misses.joinToString("\n")) { misses.isEmpty() shouldBe true }
  }

  @Test
  fun everyAvifDecodesToItsStoredSamplesAndItsColor() {
    assumeTrue("Android decodes AVIF from API 31", Build.VERSION.SDK_INT >= Build.VERSION_CODES.S)

    for (tagged in ColorPictures.AVIFS + ColorPictures.NCLX_BT709_FULL_EDGE_CHROMA) {
      val file = tagged.bytes()
      val picture = assertStoredSamples(file, "$tagged")

      val conversion = withClue("$tagged") { file.conversionHere().shouldNotBeNull() }
      withClue("$tagged") { picture.limits shouldBe conversion.limits }
      val want = tagged.ycbcr.argbThrough(conversion.matrix, conversion.fullRange, file)
      val read = picture.bitmap.getPixel(picture.bitmap.width / 2, picture.bitmap.height / 2)
      val off = channelsOff(read, want)
      withClue("$tagged read ${read.hex()} where its YCbCr is ${want.hex()}, $off off") {
        (off <= CODED_TOLERANCE) shouldBe true
      }
    }
  }

  @Test
  fun everyHeicDecodesToItsStoredSamplesAndItsColor() {
    assumeTrue("Android decodes HEIC from API 28", Build.VERSION.SDK_INT >= Build.VERSION_CODES.P)

    val first = ColorPictures.HEICS.first().bytes()
    val decodes = BitmapFactory.decodeByteArray(first, 0, first.size) != null
    assumeTrue(HEIC_FIXTURE_UNDECODED, decodes)

    for (tagged in ColorPictures.HEICS + ColorPictures.HEIC_NCLX_BT709_FULL_EDGE_CHROMA) {
      assertStoredSamples(tagged.bytes(), "$tagged")
    }
  }

  private fun assertHidden(
    file: ByteArray,
    stored: Int,
    what: String,
  ) {
    val unhidden = decodeCentre(file)
    assumeTrue("This Android decodes $what as if it were absent", unhidden != stored)

    val picture =
      withClue("the $what picture did not decode") {
        ImageSource.ofBytes(file).decode(context = null).shouldNotBeNull()
      }
    withClue("the $what picture was converted") { picture.bitmap.centre().toUInt() shouldBe stored.toUInt() }
  }

  private fun assertStoredSamples(
    file: ByteArray,
    what: String,
  ): DecodedPicture {
    val coding = withClue(what) { pictureYcbcrCoding(file).shouldNotBeNull() }
    val avif = coding.codec == CodecKind.Av1
    val tenBit = coding.tenBitSamples
    val sdk = Build.VERSION.SDK_INT
    val srgb = file.describedAsSrgb()
    val restated =
      heifWithRestatedColor(srgb) { _, fullRange, _ ->
        checkNotNull(restatedForDecoder(coding.reading, fullRange, sdk, avif, tenBit)).copy(nclx = false)
      }
    val described =
      when (restated) {
        is RestatedHeif.Restated -> restated.bytes
        is RestatedHeif.Unrestated -> restated.bytes.also { withClue(what) { it shouldBeSameInstanceAs srgb } }
        is UnturnedHeif.Refused -> fail("$what was refused, ${restated.message}")
      }
    val stored = decodeCentre(described)
    val picture =
      withClue("$what did not decode") { ImageSource.ofBytes(file).decode(context = null).shouldNotBeNull() }

    assertSameLight(file, picture, what)
    withClue("$what was converted") { picture.bitmap.centre().toUInt() shouldBe stored.toUInt() }
    return picture
  }

  private fun assertSameLight(
    file: ByteArray,
    picture: DecodedPicture,
    what: String,
  ) {
    withClue("$what's color") { pictureLight(picture.color, PROBE) shouldBe pictureLight(pictureColor(file), PROBE) }
  }

  private fun decodeCentre(file: ByteArray): Int {
    val options = BitmapFactory.Options().apply { inPremultiplied = false }
    val bitmap =
      withClue("the picture did not decode") {
        BitmapFactory.decodeByteArray(file, 0, file.size, options).shouldNotBeNull()
      }
    return bitmap.centre().also { bitmap.recycle() }
  }

  private fun Bitmap.centre(): Int = getPixel(width / 2, height / 2)

  private companion object {
    val SIDE = Size(4, 4)
    const val SOFT_TEXEL = 0x8040C080.toInt()
    const val RGBA = 4
    const val MAX_SAMPLE = 0xFFFF
    const val HALF_FLOAT_STEP = 16
    const val SIXTEEN_BIT_STEP_BEFORE_API29 = 38
    const val CODED_TOLERANCE = 2
    val PROBE = intArrayOf(ColorPictures.TEXEL, 0xFF204080.toInt(), 0xFFC0A060.toInt(), 0xFFFFFFFF.toInt())
  }
}

internal fun ByteArray.describedAsSrgb(): ByteArray =
  copyOf().apply {
    indexOf("prof").takeIf { it >= 0 }?.let { "xxxx".encodeToByteArray().copyInto(this, it - BOX_TYPE_BEFORE_COLOR) }
    indexOf("nclx").takeIf { it >= 0 }?.let { byteArrayOf(0, SRGB_PRIMARIES, 0, SRGB_TRANSFER).copyInto(this, it + 4) }
  }

private fun ByteArray.indexOf(type: String): Int = String(this, Charsets.ISO_8859_1).indexOf(type)

private const val BOX_TYPE_BEFORE_COLOR = 4
private const val SRGB_PRIMARIES: Byte = 1
private const val SRGB_TRANSFER: Byte = 13
