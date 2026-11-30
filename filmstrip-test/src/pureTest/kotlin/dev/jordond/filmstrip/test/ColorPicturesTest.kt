package dev.jordond.filmstrip.test

import dev.jordond.filmstrip.color.pictureSrgbCodes
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.picture.pictureColor
import io.kotest.assertions.withClue
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import kotlin.test.Test
import kotlin.test.assertFailsWith

/**
 * The shape of the pictures described by PNG color chunks and by HEIF `colr` boxes.
 *
 * Each PNG is walked chunk by chunk, every checksum is worked again from a lookup table, every color chunk is read
 * back field by field and the image data is inflated to the texel. Each AVIF and HEIC is walked box by box down to its
 * item properties, and its `iloc` extent must land on the codestream inside `mdat`. The HEVC configuration is walked
 * down to its parameter sets, and core reads its sequence parameter set as far as the range and color it signals.
 */
class ColorPicturesTest : ColorPicturesCase() {
  @Test
  fun everyPngWritesItsColorChunksBetweenTheHeaderAndTheImageData() {
    val expected =
      mapOf(
        ColorPictures.CICP_DISPLAY_P3 to listOf("cICP"),
        ColorPictures.CICP_BT709 to listOf("cICP"),
        ColorPictures.CICP_LINEAR to listOf("cICP"),
        ColorPictures.GAMMA_LINEAR to listOf("gAMA"),
        ColorPictures.GAMMA_SRGB to listOf("gAMA", "cHRM"),
        ColorPictures.GAMMA_DISPLAY_P3 to listOf("gAMA", "cHRM"),
        ColorPictures.CHROMATICITIES_DISPLAY_P3 to listOf("cHRM"),
        ColorPictures.SRGB_CHUNK to listOf("sRGB"),
        ColorPictures.PRECEDENCE to listOf("cICP", "iCCP", "gAMA"),
        ColorPictures.ICCP_OVER_GAMMA to listOf("iCCP", "gAMA"),
        ColorPictures.SRGB_OVER_GAMMA to listOf("sRGB", "gAMA"),
      )

    expected.keys shouldBe ColorPictures.PNGS.toSet()
    for ((picture, colorChunks) in expected) {
      val types = pngChunks(picture.pngOf(SIZE)).map { it.type }

      withClue("$picture chunks") { types shouldBe listOf("IHDR") + colorChunks + listOf("IDAT", "IEND") }
    }
    for (picture in ColorPictures.HDR_PNGS) {
      withClue("$picture") {
        pngChunks(picture.pngOf(SIZE)).map { it.type } shouldBe listOf("IHDR", "cICP", "IDAT", "IEND")
      }
    }
  }

  @Test
  fun everyChunkChecksumCoversItsTypeAndData() {
    val pngs = ColorPictures.PNGS.map { it.pngOf(SIZE) } + ColorPictures.HDR_PNGS.map { it.pngOf(SIZE) }

    for ((index, png) in pngs.withIndex()) {
      for (chunk in pngChunks(png)) {
        withClue("$index ${chunk.type}") { chunk.crc shouldBe tableCrc32(chunk.type.encodeToByteArray() + chunk.data) }
      }
    }
  }

  @Test
  fun anSrgbChunkAndASrgbGammaMatchTheirPublishedBytes() {
    val srgb = ColorPictures.SRGB_CHUNK.pngOf(SIZE)
    val gamma = ColorPictures.GAMMA_SRGB.pngOf(SIZE)

    srgb.copyOfRange(COLOR_CHUNK_OFFSET, COLOR_CHUNK_OFFSET + SRGB_CHUNK.size) shouldBe SRGB_CHUNK
    gamma.copyOfRange(COLOR_CHUNK_OFFSET, COLOR_CHUNK_OFFSET + SRGB_GAMA_CHUNK.size) shouldBe SRGB_GAMA_CHUNK
  }

  @Test
  fun everyColorChunkHoldsTheFieldsItWasGiven() {
    for (picture in ColorPictures.PNGS) {
      val chunks = pngChunks(picture.pngOf(SIZE)).associateBy { it.type }
      val color = picture.color

      withClue("$picture cICP") {
        chunks["cICP"]?.data?.map { it.toInt() and 0xFF } shouldBe color.cicp?.let(::cicpBytes)
      }
      withClue("$picture gAMA") { chunks["gAMA"]?.data?.int32At(0) shouldBe color.gamma }
      withClue("$picture sRGB") { chunks["sRGB"]?.data?.uInt8At(0) shouldBe color.srgbIntent }
      val chromaticities = chunks["cHRM"]?.data?.let { cHRM -> List(8) { cHRM.int32At(it * 4) } }
      withClue("$picture cHRM") { chromaticities shouldBe color.chromaticities?.values }
      if (picture.profile == null) {
        withClue("$picture iCCP") { chunks["iCCP"].shouldBeNull() }
      } else {
        val iccp = chunks.getValue("iCCP").data
        val profileAt = "ICC profile".length + 2
        withClue("$picture profile") { storedInflate(iccp.copyOfRange(profileAt, iccp.size)) shouldBe picture.profile }
      }
    }
  }

  @Test
  fun theCicpPicturesCarryTheirCodePoints() {
    cicpBytes(ColorPictures.CICP_DISPLAY_P3.color.cicp!!) shouldBe listOf(12, 13, 0, 1)
    cicpBytes(ColorPictures.CICP_BT709.color.cicp!!) shouldBe listOf(1, 1, 0, 1)
    cicpBytes(ColorPictures.CICP_LINEAR.color.cicp!!) shouldBe listOf(1, 8, 0, 1)
    cicpBytes(ColorPictures.CICP_PQ.cicp) shouldBe listOf(9, 16, 0, 1)
    cicpBytes(ColorPictures.CICP_HLG.cicp) shouldBe listOf(9, 18, 0, 1)
  }

  @Test
  fun everyEightBitPngStoresItsTexelAtEveryPixel() {
    for (picture in ColorPictures.PNGS) {
      val chunks = pngChunks(picture.pngOf(SIZE))
      val header = chunks.first().data
      val rows = storedInflate(chunks.single { it.type == "IDAT" }.data)
      val texel = AuthoredColors.channelsOf(picture.texel) + (picture.texel ushr 24)

      withClue("$picture") { listOf(header.uInt8At(BIT_DEPTH), header.uInt8At(COLOR_TYPE)) shouldBe listOf(8, RGBA) }
      withClue("$picture rows") { rows.size shouldBe SIZE.height * (SIZE.width * 4 + 1) }
      for (row in 0 until SIZE.height) {
        val start = row * (SIZE.width * 4 + 1)
        withClue("$picture filter") { rows.uInt8At(start) shouldBe 0 }
        val pixels = (0 until SIZE.width * 4).map { rows.uInt8At(start + 1 + it) }
        withClue("$picture row $row") { pixels shouldBe List(SIZE.width) { texel }.flatten() }
      }
    }
  }

  @Test
  fun everyHdrPngStoresItsSixteenBitTexel() {
    for (picture in ColorPictures.HDR_PNGS) {
      val chunks = pngChunks(picture.pngOf(SIZE))
      val header = chunks.first().data
      val rows = storedInflate(chunks.single { it.type == "IDAT" }.data)
      val stride = SIZE.width * 8 + 1

      withClue("$picture") { listOf(header.uInt8At(BIT_DEPTH), header.uInt8At(COLOR_TYPE)) shouldBe listOf(16, RGBA) }
      withClue("$picture rows") { rows.size shouldBe SIZE.height * stride }
      val last = (SIZE.height - 1) * stride + 1 + (SIZE.width - 1) * 8
      withClue("$picture last pixel") { List(4) { rows.uInt16At(last + it * 2) } shouldBe picture.texel }
    }
  }

  @Test
  fun theTexelsSitMidRange() {
    val inside = AuthoredColors.MID_RANGE.first + 1 until AuthoredColors.MID_RANGE.last
    val channels = AuthoredColors.channelsOf(ColorPictures.TEXEL)

    withClue("$channels inside $inside") { channels.all { it in inside } shouldBe true }
    withClue("$channels distinct") { channels.toSet().size shouldBe 3 }
    for (picture in ColorPictures.HDR_PNGS) {
      withClue("$picture") { picture.texel.take(3).all { it in SIXTEEN_BIT_MID_RANGE } shouldBe true }
    }
  }

  @Test
  fun refusesASixteenBitTexelOutOfRange() {
    assertFailsWith<IllegalArgumentException> { OverlayPixels.sixteenBitPngOf(SIZE, listOf(0, 0, 0x10000, 0)) }
    assertFailsWith<IllegalArgumentException> { OverlayPixels.sixteenBitPngOf(SIZE, listOf(0, 0, 0)) }
  }

  @Test
  fun everyDescriptionOfOnePictureGivesTheTexelADifferentColor() {
    val descriptions =
      mapOf(
        ColorPictures.PRECEDENCE to 3,
        ColorPictures.ICCP_OVER_GAMMA to 2,
        ColorPictures.SRGB_OVER_GAMMA to 2,
      )

    for ((picture, count) in descriptions) {
      val readings = singleDescriptions(picture).map(::srgbCodesOf)

      withClue("$picture descriptions") { readings.size shouldBe count }
      withClue("$picture reads $readings") { readings.toSet().size shouldBe readings.size }
      withClue("$picture reads its first description") { srgbCodesOf(picture) shouldBe readings.first() }
    }
  }

  /**
   * One picture per color description [picture] carries, each holding only that description, in the order a reader
   * prefers them.
   */
  private fun singleDescriptions(picture: PngPicture): List<PngPicture> {
    val color = picture.color
    val gamma = PngColor(gamma = color.gamma, chromaticities = color.chromaticities)
    val hasGamma = color.gamma != null || color.chromaticities != null
    return listOfNotNull(
      color.cicp?.let { PngPicture("$picture cICP", PngColor(cicp = it), null, picture.texel) },
      picture.profile?.let { PngPicture("$picture iCCP", PngColor(), it, picture.texel) },
      color.srgbIntent?.let { PngPicture("$picture sRGB", PngColor(srgbIntent = it), null, picture.texel) },
      if (hasGamma) PngPicture("$picture gAMA", gamma, null, picture.texel) else null,
    )
  }

  private fun srgbCodesOf(picture: PngPicture): List<Int> =
    pictureSrgbCodes(pictureColor(picture.pngOf(SIZE)), intArrayOf(picture.texel)).toList()

  private fun cicpBytes(cicp: CicpTag): List<Int> =
    listOf(cicp.primaries, cicp.transfer, cicp.matrix, if (cicp.fullRange) 1 else 0)

  private companion object {
    val SIZE = Size(5, 3)

    // An sRGB chunk with the perceptual intent, and a gAMA of 45455, as every PNG writer emits them.
    val SRGB_CHUNK = hex("0000000173524742" + "00" + "aece1ce9")
    val SRGB_GAMA_CHUNK = hex("0000000467414d41" + "0000b18f" + "0bfc6105")

    fun hex(digits: String): ByteArray = digits.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
  }
}
