package dev.jordond.filmstrip.test

import dev.jordond.filmstrip.color.CodestreamSignal
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.picture.pictureYcbcrCoding
import io.kotest.assertions.withClue
import io.kotest.matchers.shouldBe
import kotlin.test.Test

/**
 * The HEIF and AVIF stills the fixtures write: the box layout, the colour boxes each picture names, and the
 * codestream behind them.
 */
class ColorStillsTest : ColorPicturesCase() {
  @Test
  fun everyStillIsFtypThenMetaThenMdat() {
    for (still in stills()) {
      val bytes = still.bytes
      val boxes = heifBoxes(bytes)
      val ftyp = boxes.named("ftyp")

      withClue("$still") { boxes.map { it.type } shouldBe listOf("ftyp", "meta", "mdat") }
      withClue("$still major brand") { bytes.textAt(ftyp.start) shouldBe still.brand }
      (ftyp.start + 8 until ftyp.end step 4).map { bytes.textAt(it) } shouldBe listOf(still.brand, "mif1", "miaf")
      val meta = bytes.childrenOf(boxes.named("meta"), fullBox = true)
      withClue("$still meta") { meta.map { it.type } shouldBe listOf("hdlr", "pitm", "iloc", "iinf", "iprp") }
      withClue("$still handler") { bytes.textAt(meta.named("hdlr").start + 8) shouldBe "pict" }
    }
  }

  @Test
  fun everyStillLocatesItsPrimaryItemOnTheCodestreamInMdat() {
    for (still in stills()) {
      val bytes = still.bytes
      val boxes = heifBoxes(bytes)
      val meta = bytes.childrenOf(boxes.named("meta"), fullBox = true)
      val primary = bytes.uInt16At(meta.named("pitm").start + 4)
      val iloc = meta.named("iloc").start + 4
      val iinf = meta.named("iinf")
      val offset = bytes.int32At(iloc + 10)
      val length = bytes.int32At(iloc + 14)

      listOf(bytes.uInt8At(iloc), bytes.uInt8At(iloc + 1), bytes.uInt16At(iloc + 2)) shouldBe listOf(0x44, 0, 1)
      listOf(iloc + 4, iloc + 6, iloc + 8).map { bytes.uInt16At(it) } shouldBe listOf(primary, 0, 1)
      withClue("$still extent offset") { offset shouldBe boxes.named("mdat").start }
      withClue("$still extent length") { length shouldBe boxes.named("mdat").end - offset }
      withClue("$still codestream") { bytes.copyOfRange(offset, offset + length) shouldBe still.codestream }
      // Version and flags, then a two byte entry count ahead of the item entries.
      val item = heifBoxes(bytes, iinf.start + 6, iinf.end).single()
      withClue("$still infe version") { bytes.uInt8At(item.start) shouldBe 2 }
      withClue("$still infe item") { bytes.uInt16At(item.start + 4) shouldBe primary }
      withClue("$still item type") { bytes.textAt(item.start + 8) shouldBe still.itemType }
    }
  }

  @Test
  fun everyStillAssociatesItsPropertiesWithTheConfigurationEssential() {
    for (still in stills()) {
      val bytes = still.bytes
      val iprp = bytes.childrenOf(bytes.childrenOf(heifBoxes(bytes).named("meta"), fullBox = true).named("iprp"))
      val properties = bytes.childrenOf(iprp.named("ipco"))
      val ipma = iprp.named("ipma").start + 4
      val count = bytes.uInt8At(ipma + 6)
      val colr = listOfNotNull(still.profile?.let { "colr" }, still.nclx?.let { "colr" })
      val configuration = properties[2]

      withClue("$still") { properties.map { it.type } shouldBe listOf("ispe", "pixi", still.configurationType) + colr }
      withClue("$still ipma entry") { listOf(bytes.int32At(ipma), bytes.uInt16At(ipma + 4)) shouldBe listOf(1, 1) }
      val associations = (0 until count).map { bytes.uInt8At(ipma + 7 + it) }
      withClue("$still ipma") { associations shouldBe properties.indices.map { if (it == 2) 0x80 or 3 else it + 1 } }
      val ispe = properties[0].start
      val size = listOf(still.size.width, still.size.height)
      withClue("$still ispe") { listOf(bytes.int32At(ispe + 4), bytes.int32At(ispe + 8)) shouldBe size }
      withClue("$still pixi") {
        (0 until 4).map { bytes.uInt8At(properties[1].start + 4 + it) } shouldBe listOf(3, 8, 8, 8)
      }
      withClue("$still") { bytes.copyOfRange(configuration.start, configuration.end) shouldBe still.configuration }
    }
  }

  @Test
  fun everyColrBoxHoldsTheFieldsItWasGiven() {
    for (still in stills()) {
      val bytes = still.bytes
      val iprp = bytes.childrenOf(bytes.childrenOf(heifBoxes(bytes).named("meta"), fullBox = true).named("iprp"))
      val colrs =
        bytes.childrenOf(iprp.named("ipco")).filter { it.type == "colr" }.associateBy { bytes.textAt(it.start) }
      val expected = listOfNotNull(still.profile?.let { "prof" }, still.nclx?.let { "nclx" })

      withClue("$still colr order") { colrs.keys.toList() shouldBe expected }
      still.nclx?.let { cicp ->
        val nclx = colrs.getValue("nclx")
        withClue("$still nclx size") { nclx.end shouldBe nclx.start + 11 }
        withClue("$still nclx") {
          listOf(4, 6, 8).map { bytes.uInt16At(nclx.start + it) } + bytes.uInt8At(nclx.start + 10) shouldBe
            listOf(cicp.primaries, cicp.transfer, cicp.matrix, if (cicp.fullRange) 0x80 else 0)
        }
      }
      colrs["prof"]?.let { prof ->
        withClue("$still prof") { bytes.copyOfRange(prof.start + 4, prof.end) shouldBe still.profile }
      }
    }
  }

  @Test
  fun theStillsCarryTheColorBoxesEachPictureNames() {
    val expected =
      mapOf(
        ColorPictures.NCLX_DISPLAY_P3 to "12/13/6 full",
        ColorPictures.NCLX_DISPLAY_P3_WITH_PROFILE to "12/13/6 full",
        ColorPictures.NCLX_BT709_LIMITED to "1/13/1 limited",
        ColorPictures.NCLX_UNSPECIFIED to "2/2/6 full",
        ColorPictures.PROFILE_DISPLAY_P3 to null,
        ColorPictures.HEIC_NCLX_BT709_FULL to "1/13/1 full",
        ColorPictures.HEIC_NCLX_BT601_FULL to "1/13/6 full",
        ColorPictures.HEIC_NCLX_BT709_LIMITED to "1/13/1 limited",
        ColorPictures.HEIC_PROFILE_DISPLAY_P3 to null,
        ColorPictures.HEIC_NCLX_LIMITED_VUI_FULL to "1/13/1 limited",
        ColorPictures.HEIC_NCLX_BT601_VUI_BT709 to "1/13/6 full",
        ColorPictures.HEIC_UNTAGGED to null,
        ColorPictures.HEIC_NCLX_BT709_VUI_DISPLAY_P3 to "1/13/1 full",
      )
    val profiles =
      mapOf(
        ColorPictures.NCLX_DISPLAY_P3_WITH_PROFILE to IccPictures.LINEAR_SRGB.profile,
        ColorPictures.PROFILE_DISPLAY_P3 to IccPictures.DISPLAY_P3.profile,
        ColorPictures.HEIC_PROFILE_DISPLAY_P3 to IccPictures.DISPLAY_P3.profile,
      )

    expected.keys shouldBe (ColorPictures.AVIFS + heics()).toSet()
    for (still in stills()) {
      withClue("$still") { still.nclx?.toString() shouldBe expected.getValue(still.picture) }
      withClue("$still profile") { still.profile shouldBe profiles[still.picture] }
      withClue("$still samples") { still.ycbcr shouldBe listOf(128, 96, 176) }
    }
  }

  @Test
  fun theAv1SequenceHeadersRangeBitMatchesTheNclxRange() {
    for (picture in ColorPictures.AVIFS) {
      val codestream = picture.codestream()

      // The sequence header OBU and its size come first, and the color range is the second highest bit of its
      // last byte.
      withClue("$picture") {
        listOf(codestream.uInt8At(0), codestream.uInt8At(1)) shouldBe listOf(SEQUENCE_HEADER_OBU, 5)
      }
      withClue("$picture range") { (codestream.uInt8At(6) and 0x40 != 0) shouldBe (picture.nclx?.fullRange ?: true) }
    }
  }

  @Test
  fun theHevcConfigurationIsMainStillPictureFourTwoZeroEightBitWithOneOfEachParameterSet() {
    for (picture in heics()) {
      val hvcC = picture.configuration()
      val arrays = parameterSets(hvcC)

      withClue("$picture") { listOf(hvcC.uInt8At(0), hvcC.uInt8At(1) and 0x1F) shouldBe listOf(1, MAIN_STILL_PICTURE) }
      withClue("$picture SPS") {
        (arrays.single { it.first == SPS }.second.uInt8At(3) and 0x1F) shouldBe MAIN_STILL_PICTURE
      }
      withClue("$picture chroma format") { (hvcC.uInt8At(16) and 0x03) shouldBe CHROMA_420 }
      withClue("$picture bit depth") {
        listOf(hvcC.uInt8At(17) and 0x07, hvcC.uInt8At(18) and 0x07) shouldBe listOf(0, 0)
      }
      withClue("$picture four byte lengths") { (hvcC.uInt8At(21) and 0x03) shouldBe 3 }
      withClue("$picture arrays") { arrays.map { it.first } shouldBe listOf(VPS, SPS, PPS) }
      for ((type, unit) in arrays) {
        withClue("$picture NAL unit $type") { (unit.uInt8At(0) ushr 1 and 0x3F) shouldBe type }
      }
    }
  }

  @Test
  fun theHevcCodestreamIsOneIdrSliceBehindItsLength() {
    for (picture in heics()) {
      val codestream = picture.codestream()

      withClue("$picture length") { codestream.int32At(0) shouldBe codestream.size - 4 }
      withClue("$picture NAL unit type") { (codestream.uInt8At(4) ushr 1 and 0x3F) shouldBe IDR_N_LP }
    }
  }

  @Test
  fun everyHevcSequenceParameterSetSignalsWhatItsVuiNames() {
    for (picture in heics()) {
      val vui = picture.vui
      val expected =
        CodestreamSignal(
          vui.color?.primaries,
          vui.color?.transfer,
          vui.color?.matrix,
          vui.fullRange.takeIf { vui.videoSignalType },
        )
      // Core reads the codestream only beside an nclx, so the picture is tagged again around its own configuration.
      val tagged =
        HeifStills.still(
          brand = "heic",
          itemType = "hvc1",
          configuration = HeifStills.box("hvcC", picture.configuration()),
          codestream = picture.codestream(),
          size = HEVC_SIZE,
          nclx = picture.nclx ?: CicpTag(1, 13, 6, true),
        )

      withClue("$picture codestream signal") { pictureYcbcrCoding(tagged)?.codestream shouldBe expected }
      if (picture.nclx != null) {
        withClue("$picture") {
          pictureYcbcrCoding(picture.bytes())?.codestream shouldBe expected
        }
      }
    }
    for (picture in ColorPictures.HEICS + ColorPictures.HEIC_UNTAGGED) {
      withClue("$picture") { picture.vui shouldBe HevcVui.Unsignalled }
    }
  }

  @Test
  fun theSignalVariantsDisagreeWithTheirNclxWhereTheirNameSays() {
    val range = ColorPictures.HEIC_NCLX_LIMITED_VUI_FULL
    withClue("$range") { listOf(range.nclx?.fullRange, range.vui.fullRange) shouldBe listOf(false, true) }
    withClue("$range color description") { range.vui.color shouldBe null }
    val matrix = ColorPictures.HEIC_NCLX_BT601_VUI_BT709
    withClue("$matrix") { listOf(matrix.nclx?.matrix, matrix.vui.color?.matrix) shouldBe listOf(6, 1) }
    withClue("$matrix range") { listOf(matrix.nclx?.fullRange, matrix.vui.fullRange) shouldBe listOf(true, true) }
    val untagged = ColorPictures.HEIC_UNTAGGED
    withClue("$untagged") { listOf(untagged.nclx, untagged.profile) shouldBe listOf(null, null) }
  }

  private fun parameterSets(hvcC: ByteArray): List<Pair<Int, ByteArray>> {
    var offset = HVCC_ARRAYS_OFFSET
    return List(hvcC.uInt8At(offset - 1)) {
      val type = hvcC.uInt8At(offset) and 0x3F
      withClue("one NAL unit of type $type") { hvcC.uInt16At(offset + 1) shouldBe 1 }
      val length = hvcC.uInt16At(offset + 3)
      val unit = hvcC.copyOfRange(offset + 5, offset + 5 + length)
      offset += 5 + length
      type to unit
    }.also { withClue("hvcC length") { offset shouldBe hvcC.size } }
  }

  private class Still(
    val picture: HeifPicture,
    val brand: String,
    val itemType: String,
    val configurationType: String,
    val configuration: ByteArray,
    val size: Size,
    val nclx: CicpTag?,
    val profile: ByteArray?,
    val codestream: ByteArray,
    val bytes: ByteArray,
    val ycbcr: List<Int>,
  ) {
    override fun toString(): String = "$picture"
  }

  private fun stills(): List<Still> =
    ColorPictures.AVIFS.map { avif ->
      Still(
        picture = avif,
        brand = "avif",
        itemType = "av01",
        configurationType = "av1C",
        configuration = AV1_CONFIGURATION,
        size = AV1_SIZE,
        nclx = avif.nclx,
        profile = avif.profile,
        codestream = avif.codestream(),
        bytes = avif.bytes(),
        ycbcr = avif.ycbcr,
      )
    } +
      heics().map { heic ->
        Still(
          picture = heic,
          brand = "heic",
          itemType = "hvc1",
          configurationType = "hvcC",
          configuration = heic.configuration(),
          size = HEVC_SIZE,
          nclx = heic.nclx,
          profile = heic.profile,
          codestream = heic.codestream(),
          bytes = heic.bytes(),
          ycbcr = heic.ycbcr,
        )
      }

  private fun heics(): List<HeicPicture> = ColorPictures.HEICS_WITH_SIGNAL_VARIANTS

  private companion object {
    val AV1_CONFIGURATION = byteArrayOf(0x81.toByte(), 0, 0x0C, 0)
  }
}
