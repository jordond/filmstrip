package dev.jordond.filmstrip.effects.overlay

import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.picture.PICTURE_PEAK_CEILING
import dev.jordond.filmstrip.picture.PictureCrop
import dev.jordond.filmstrip.picture.pictureCropOf
import dev.jordond.filmstrip.test.ColorPictures
import dev.jordond.filmstrip.test.OrientedPictures
import io.kotest.matchers.ints.shouldBeGreaterThanOrEqual
import io.kotest.matchers.longs.shouldBeLessThanOrEqual
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.types.shouldBeInstanceOf
import java.nio.ByteBuffer
import java.util.zip.CRC32
import kotlin.test.Test

class StillSizingHostTest {
  @Test
  fun aPictureWithinTheTargetIsNotReduced() {
    stillSampling(Size(4000, 3000), StillTarget(4096, 12_000_000L)) shouldBe StillSampling(1, Size(4000, 3000))
  }

  @Test
  fun aPictureJustPastTheSideIsDecodedWhole() {
    stillSampling(Size(4160, 3120), StillTarget(4096, Long.MAX_VALUE)) shouldBe StillSampling(1, Size(4096, 3072))
  }

  @Test
  fun aPictureWellPastTheSideIsSampledByTheLargestPowerOfTwoThatStaysAtLeastTheTarget() {
    stillSampling(Size(9000, 6000), StillTarget(4096, Long.MAX_VALUE)) shouldBe StillSampling(2, Size(4096, 2730))
    stillSampling(Size(8200, 100), StillTarget(4096, Long.MAX_VALUE)) shouldBe StillSampling(2, Size(4096, 49))
    stillSampling(Size(16384, 8192), StillTarget(4096, Long.MAX_VALUE)) shouldBe StillSampling(4, Size(4096, 2048))
  }

  @Test
  fun aPictureOnAnExactPowerOfTwoNeedsNoResample() {
    stillSampling(Size(8192, 4096), StillTarget(4096, Long.MAX_VALUE)) shouldBe StillSampling(2, Size(4096, 2048))
  }

  @Test
  fun aPicturePastTheTexelCountLandsOnTheCountNotBelowIt() {
    stillSampling(Size(8000, 6000), StillTarget(16384, 12_000_000L)) shouldBe StillSampling(2, Size(4000, 3000))
    val landed = stillSampling(Size(4000, 3000), StillTarget(16384, 11_999_999L))
    landed.sample shouldBe 1
    (landed.target.width.toLong() * landed.target.height) shouldBeLessThanOrEqual 11_999_999L
    landed.target.width shouldBeGreaterThanOrEqual 3999
  }

  @Test
  fun aResampleKeepsAFlatPictureFlatAndWeightsByAlpha() {
    val flat = IntArray(5 * 3) { 0xFF336699.toInt() }
    resampleStraight(flat, Size(5, 3), Size(4, 2)).toList() shouldBe List(8) { 0xFF336699.toInt() }
    val pair = intArrayOf(0xFFFF0000.toInt(), 0x00000000)
    resampleStraight(pair, Size(2, 1), Size(1, 1)).single() shouldBe 0x80FF0000.toInt()
  }

  @Test
  fun aSampledDecodeThatLandsExactlyOnTheTargetIsStillReportedAsScaled() {
    val target = StillTarget(4096, Long.MAX_VALUE)
    val power = Size(8192, 4096)
    val sampling = stillSampling(power, target)
    stillScaledFrom(power, sampling.target) shouldBe power
    val photo = Size(8000, 6000)
    val twelve = stillSampling(photo, StillTarget(16384, 12_000_000L))
    stillScaledFrom(photo, twelve.target) shouldBe photo
  }

  @Test
  fun aPictureDrawnAtItsOwnSizeIsNotReportedAsScaled() {
    stillScaledFrom(Size(4000, 3000), Size(4000, 3000)).shouldBeNull()
  }

  @Test
  fun aCropOnlyAllowsAReductionThatKeepsWholeTexels() {
    val target = StillTarget(16384, 12_000_000L)
    val aligned = stillSampling(Size(8000, 6000), target, PictureCrop(16, 8, Size(8000, 6000)))
    aligned shouldBe StillSampling(2, Size(4000, 3000))
    val unaligned = stillSampling(Size(8000, 6000), target, PictureCrop(3, 0, Size(8000, 6000)))
    unaligned shouldBe StillSampling(1, Size(4000, 3000))
  }

  @Test
  fun aSmallClapOnAHugeStoredSizeIsRefusedByTheStoredSize() {
    val huge = withStoredSize(ColorPictures.HEIC_NCLX_BT709_FULL.bytes(), 60_000)
    val clapped = OrientedPictures.heifWithProperties(huge, listOf(OrientedPictures.cleanAperture(100, 100)))
    pictureCropOf(clapped).shouldNotBeNull().size shouldBe Size(100, 100)

    val decoded = decodeStillBitmap(clapped, StillTarget(4096, 12_000_000L), boundsOf = { null })

    decoded.shouldBeInstanceOf<StillBitmap.Refused>().message shouldContain "60000 by 60000"
  }

  @Test
  fun aPictureWhoseContainerCannotBeReadIsHeldToTheDecodersBounds() {
    val unknown = ByteArray(64) { 7 }

    val huge = decodeStillBitmap(unknown, StillTarget(4096, 12_000_000L), boundsOf = { Size(60_000, 60_000) })

    huge.shouldBeInstanceOf<StillBitmap.Refused>().message shouldContain "60000 by 60000"
  }

  @Test
  fun aPictureWhoseSizeNobodyCanReadIsRefusedByName() {
    val unknown = ByteArray(64) { 7 }

    val refused = decodeStillBitmap(unknown, StillTarget(4096, 12_000_000L), boundsOf = { null })

    refused.shouldBeInstanceOf<StillBitmap.Refused>().message shouldContain "could read its size"
  }

  @Test
  fun aResampleAtFiveToFourWeighsEachSourceTexelByHowMuchOfTheOutputItCovers() {
    val ramp = intArrayOf(gray(0), gray(40), gray(80), gray(120), gray(160))

    resampleStraight(ramp, Size(5, 1), Size(4, 1)).toList() shouldBe listOf(gray(8), gray(56), gray(104), gray(152))
    resampleStraight(ramp, Size(1, 5), Size(1, 4)).toList() shouldBe listOf(gray(8), gray(56), gray(104), gray(152))
  }

  @Test
  fun aResampleAtSevenToThreeWeighsColourByAlphaAndAlphaByArea() {
    val row =
      intArrayOf(texel(255, 90), texel(255, 30), texel(0, 200), texel(255, 60), texel(128, 240), texel(0, 10), 0)

    resampleStraight(row, Size(7, 1), Size(3, 1)).toList() shouldBe
      listOf(texel(219, 60), texel(146, 105), texel(18, 240))
  }

  @Test
  fun aPeakJustUnderTheCeilingPassesAndOneTexelPastItIsRefusedByName() {
    val edge = 1
    var texels = PICTURE_PEAK_CEILING / PEAK_BYTES_PER_TEXEL
    stillPeakRefusal(Size(texels.toInt(), edge)).shouldBeNull()
    texels += 1
    val refusal = stillPeakRefusal(Size(texels.toInt(), edge)).shouldNotBeNull()
    refusal shouldContain "$PICTURE_PEAK_CEILING bytes"
  }

  @Test
  fun aHostileHeaderIsRefusedBeforeAnythingIsDecoded() {
    val bytes = pngHeader(60_000, 60_000)

    val decoded = decodeStillBitmap(bytes, StillTarget(4096, 12_000_000L))

    decoded.shouldBeInstanceOf<StillBitmap.Refused>().message shouldContain "60000 by 60000"
  }

  private fun gray(value: Int): Int = texel(255, value) or (value shl 8) or value

  private fun texel(
    alpha: Int,
    red: Int,
  ): Int = (alpha shl 24) or (red shl 16)

  private fun withStoredSize(
    heif: ByteArray,
    side: Int,
  ): ByteArray {
    val at = String(heif, Charsets.ISO_8859_1).indexOf("ispe") + 8
    val edited = heif.copyOf()
    ByteBuffer.wrap(edited).putInt(at, side).putInt(at + 4, side)
    return edited
  }

  private fun pngHeader(
    width: Int,
    height: Int,
  ): ByteArray {
    val chunk = ByteBuffer.allocate(IHDR_BYTES + 4)
    chunk.put("IHDR".toByteArray())
    chunk.putInt(width)
    chunk.putInt(height)
    chunk.put(byteArrayOf(8, 6, 0, 0, 0))
    val crc = CRC32().apply { update(chunk.array(), 0, chunk.position()) }
    val header = ByteBuffer.allocate(SIGNATURE.size + CHUNK_BYTES)
    header.put(SIGNATURE)
    header.putInt(IHDR_BYTES)
    header.put(chunk.array(), 0, chunk.position())
    header.putInt(crc.value.toInt())
    return header.array()
  }

  private companion object {
    const val PEAK_BYTES_PER_TEXEL = 20L
    const val IHDR_BYTES = 13
    const val CHUNK_BYTES = 4 + 4 + IHDR_BYTES + 4
    val SIGNATURE = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)
  }
}
