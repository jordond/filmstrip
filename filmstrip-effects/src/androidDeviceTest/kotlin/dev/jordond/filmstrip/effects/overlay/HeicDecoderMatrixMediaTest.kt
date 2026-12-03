package dev.jordond.filmstrip.effects.overlay

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Build
import dev.jordond.filmstrip.color.nearestReadable
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.ImageSource
import dev.jordond.filmstrip.picture.heif.UnturnedHeif
import dev.jordond.filmstrip.picture.heif.heifWithExplicitCodestreamColor
import dev.jordond.filmstrip.picture.pictureYcbcrCoding
import dev.jordond.filmstrip.picture.withColorDescriptionsHidden
import dev.jordond.filmstrip.test.CicpTag
import dev.jordond.filmstrip.test.ColorPictures
import dev.jordond.filmstrip.test.HeicPicture
import dev.jordond.filmstrip.test.HeifStills
import io.kotest.assertions.withClue
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import org.junit.Assume.assumeTrue
import kotlin.test.Test

class HeicDecoderMatrixMediaTest {
  @Test
  fun everyHeicDecodesWhereItsDecoderLandsIt() {
    assumeHeicDecodes()
    val misses = pictures().mapNotNull { arrival("$it", it.bytes(), it) }

    withClue(misses.joinToString("\n")) { misses.isEmpty() shouldBe true }
  }

  @Test
  fun everyHeicGridDecodesWhereItsDecoderLandsIt() {
    assumeHeicDecodes()
    val grids = pictures().filter { it.nclx != null }
    val first = grids.first().gridBytes()
    assumeTrue(HEIC_GRID_UNDECODED, BitmapFactory.decodeByteArray(first, 0, first.size) != null)
    val misses = grids.mapNotNull { arrival("$it grid", it.gridBytes(), it) }

    withClue(misses.joinToString("\n")) { misses.isEmpty() shouldBe true }
  }

  @Test
  fun aHeicWhoseCodestreamDiffersFromItsNclxOnlyInPrimariesDecodesWhereItsDecoderLandsIt() {
    assumeHeicDecodes()
    val picture = ColorPictures.HEIC_NCLX_BT709_VUI_DISPLAY_P3

    arrival("$picture", picture.bytes(), picture).shouldBeNull()
  }

  @Test
  fun everyMatrixLandsWhereThisApiLevelLandsItAndNamesItsLimit() {
    assumeHeicDecodes()
    val misses =
      MATRICES.flatMap { matrix ->
        listOf(true, false).mapNotNull { full ->
          val coding = Coding(matrix, full)
          conversion(coding, recording(coding).ownConversion())
        }
      }

    withClue(misses.joinToString("\n")) { misses.isEmpty() shouldBe true }
  }

  @Test
  fun belowApi33ABt709OrBt2020HeicLandsThroughBt601AndSaysSo() {
    assumeHeicDecodes()
    assumeTrue("Android's HEIC decoder reads BT.709 and BT.2020 from API 33", Build.VERSION.SDK_INT < WIDE_MATRIX_API)
    val misses =
      listOf(true, false).flatMap { full ->
        listOf(BT709, BT2020).mapNotNull { matrix -> landedThrough(Coding(matrix, full), BT601) }
      }

    withClue(misses.joinToString("\n")) { misses.isEmpty() shouldBe true }
  }

  @Test
  fun onApi33ABt709HeicAtLimitedRangeLandsThroughTheNearestMatrixAndSaysSo() {
    assumeHeicDecodes()
    assumeTrue("This test pins API 33's HEIC decoder", Build.VERSION.SDK_INT == WIDE_MATRIX_API)
    val limited = Coding(BT709, false)
    val readable = readableMatrices(false, WIDE_MATRIX_API, avif = false, tenBit = false)
    val nearest = checkNotNull(pictureYcbcrCoding(recording(limited))?.reading?.nearestReadable(readable)).matrix
    val misses =
      listOfNotNull(
        landedThrough(limited, nearest),
        exact(Coding(BT709, true)),
        exact(Coding(BT2020, true)),
        exact(Coding(BT2020, false)),
      )

    withClue(misses.joinToString("\n")) { misses.isEmpty() shouldBe true }
  }

  @Test
  fun fromApi34EveryBt709AndBt2020HeicLandsAsItsNclxGives() {
    assumeHeicDecodes()
    assumeTrue("Android's HEIC decoder reads every BT.709 HEIC from API 34", Build.VERSION.SDK_INT > WIDE_MATRIX_API)
    val misses =
      listOf(BT709, BT2020).flatMap { matrix ->
        listOf(true, false).mapNotNull { full -> exact(Coding(matrix, full)) }
      }

    withClue(misses.joinToString("\n")) { misses.isEmpty() shouldBe true }
  }

  @Test
  fun anHdHeicLandsAsASmallOneDoes() {
    assumeHeicDecodes()
    val first = hdRecording(Coding(BT709, true))
    assumeTrue(HEIC_HD_UNDECODED, BitmapFactory.decodeByteArray(first, 0, first.size) != null)
    val misses =
      listOf(BT709, UNSPECIFIED, BT601, SMPTE_240, BT2020).flatMap { matrix ->
        listOf(true, false).mapNotNull { full ->
          val coding = Coding(matrix, full)
          val landsAs = checkNotNull(hdRecording(coding).ownConversion()).let { Coding(it.matrix, it.fullRange) }
          miss("HD HEIC nclx $coding", decoded(hdRecording(coding)), YCBCR, landsAs)
        }
      }

    withClue(misses.joinToString("\n")) { misses.isEmpty() shouldBe true }
  }

  @Test
  fun everyHeicHandedOverAsItStandsDecodesAsItsCodestreamSignals() {
    assumeHeicDecodes()
    val misses =
      pictures().mapNotNull { picture ->
        val hidden = picture.bytes().withColorDescriptionsHidden()
        val bitmap = checkNotNull(BitmapFactory.decodeByteArray(hidden, 0, hidden.size, straight())) { "$picture" }
        codestreamMiss("$picture as it stands", bitmap, picture)
      }

    withClue(misses.joinToString("\n")) { misses.isEmpty() shouldBe true }
  }

  @Test
  fun everyCodestreamPairingLandsAsThisApiLevelReadsIt() {
    assumeHeicDecodes()
    val misses =
      CODESTREAM_PAIRS.flatMap { (matrix, primaries) ->
        listOf(true, false).mapNotNull { full ->
          val stated = heifWithExplicitCodestreamColor(recording(Coding(matrix, full), primaries, UNSPECIFIED))
          val file = stated.shouldBeInstanceOf<UnturnedHeif.Handed>().bytes
          val bitmap = checkNotNull(BitmapFactory.decodeByteArray(file, 0, file.size, straight()))
          val what = "codestream primaries $primaries, ${Coding(matrix, full)}"
          codestreamMiss(what, bitmap, YCBCR, primaries, matrix, full)
        }
      }

    withClue(misses.joinToString("\n")) { misses.isEmpty() shouldBe true }
  }

  @Test
  fun theCodestreamPairsHoldEveryPairingInsideAndOnEachSide() {
    val misses =
      PAIRINGS.flatMap { pairing ->
        listOfNotNull(
          "no pair inside $pairing".takeIf { CODESTREAM_PAIRS.none { pairing.holds(it.matrix, it.primaries) } },
          "no pair with only the matrix of $pairing".takeIf {
            CODESTREAM_PAIRS.none { it.matrix in pairing.matrices && it.primaries !in pairing.primaries }
          },
          "no pair with only the primaries of $pairing".takeIf {
            CODESTREAM_PAIRS.none { it.matrix !in pairing.matrices && it.primaries in pairing.primaries }
          },
        ) +
          pairing.matrices.mapNotNull { matrix ->
            "no pair inside $pairing states matrix $matrix".takeIf {
              CODESTREAM_PAIRS.none { it.matrix == matrix && pairing.holds(it.matrix, it.primaries) }
            }
          } +
          pairing.primaries.mapNotNull { primaries ->
            "no pair inside $pairing states primaries $primaries".takeIf {
              CODESTREAM_PAIRS.none { it.primaries == primaries && pairing.holds(it.matrix, it.primaries) }
            }
          }
      }

    withClue(misses.joinToString("\n")) { misses.isEmpty() shouldBe true }
  }

  private fun pictures(): List<HeicPicture> =
    ColorPictures.HEICS_WITH_SIGNAL_VARIANTS + ColorPictures.HEIC_NCLX_BT709_FULL_EDGE_CHROMA

  private fun assumeHeicDecodes() {
    assumeTrue("Android decodes HEIC from API 28", Build.VERSION.SDK_INT >= HEIC_API)
    val first = ColorPictures.HEICS.first().bytes()
    assumeTrue(HEIC_FIXTURE_UNDECODED, BitmapFactory.decodeByteArray(first, 0, first.size) != null)
  }

  private fun decoded(file: ByteArray): Bitmap =
    checkNotNull(ImageSource.ofBytes(file).decode(context = null)) { "the overlay decode handed back nothing" }.bitmap

  private fun arrival(
    what: String,
    file: ByteArray,
    picture: HeicPicture,
  ): String? {
    val decoded = checkNotNull(ImageSource.ofBytes(file).decode(context = null)) { "$what handed back nothing" }
    val nclx = picture.nclx
    val conversion =
      if (nclx == null) {
        checkNotNull(file.conversionHere()) { "$what has no conversion" }
      } else {
        checkNotNull(file.ownConversion(nclx.fullRange)) { "$what is refused" }
      }
    if (decoded.limits != conversion.limits) return "$what reported ${decoded.limits}, not ${conversion.limits}"
    val lands = Coding(conversion.matrix, conversion.fullRange)
    return handedMiss(what, file, lands) ?: miss(what, decoded.bitmap, picture.ycbcr, lands)
  }

  private fun conversion(
    coding: Coding,
    conversion: DecoderConversion?,
  ): String? {
    val file = recording(coding)
    if (conversion.refused) return file.refusalMiss("HEIC nclx $coding", conversion)
    checkNotNull(conversion)
    val picture = checkNotNull(ImageSource.ofBytes(file).decode(context = null)) { "HEIC nclx $coding" }
    if (picture.limits !=
      conversion.limits
    ) {
      return "HEIC nclx $coding reported ${picture.limits}, not ${conversion.limits}"
    }
    val lands = Coding(conversion.matrix, conversion.fullRange)
    return handedMiss("HEIC nclx $coding", file, lands) ?: miss("HEIC nclx $coding", picture.bitmap, YCBCR, lands)
  }

  private fun exact(coding: Coding): String? =
    conversion(coding, DecoderConversion(coding.matrix, coding.fullRange, emptyList()))

  private fun landedThrough(
    coding: Coding,
    matrix: Int,
  ): String? {
    val conversion = checkNotNull(recording(coding).ownConversion())
    val limit = conversion.limits.filterIsInstance<DecoderLimit.LandedThrough>().singleOrNull()
    val named = limit != null && limit.nearest.withinBound && conversion.matrix == matrix
    return "HEIC nclx $coding lands through ${conversion.matrix} with ${conversion.limits}".takeUnless { named }
      ?: conversion(coding, conversion)
  }

  private fun handedMiss(
    what: String,
    file: ByteArray,
    lands: Coding,
  ): String? {
    val handed = file.forAndroidDecoder(Build.VERSION.SDK_INT).bytes
    val signal = pictureYcbcrCoding(handed)?.codestream ?: return "$what reaches the decoder with no codestream read"
    val reading = codestreamConversion(signal.primaries, signal.matrix, signal.fullRange ?: false)
    val want = if (lands.matrix in BT601_MATRICES) Coding(BT601, lands.fullRange) else lands
    return "$what reaches the decoder as $signal, read as $reading where it lands on $lands".takeIf { reading != want }
  }

  private fun recording(
    coding: Coding,
    primaries: Int = BT709,
    transfer: Int = SRGB_TRANSFER,
  ): ByteArray {
    val file = ColorPictures.HEIC_NCLX_BT709_FULL.bytes()
    val nclx = String(file, Charsets.ISO_8859_1).indexOf("nclx") + 4
    val range = if (coding.fullRange) FULL_RANGE else 0
    val fields = byteArrayOf(0, primaries.toByte(), 0, transfer.toByte(), 0, coding.matrix.toByte(), range)
    return file.also { fields.copyInto(it, nclx) }
  }

  private fun hdRecording(coding: Coding): ByteArray =
    HeifStills.still(
      brand = "heic",
      itemType = "hvc1",
      configuration = hvcc(HD_HVCC.hex()),
      codestream = HD_SLICE.hex(),
      size = HD_SIZE,
      nclx = CicpTag(BT709, SRGB_TRANSFER, coding.matrix, coding.fullRange),
    )

  private fun miss(
    what: String,
    bitmap: Bitmap,
    ycbcr: List<Int>,
    coding: Coding,
  ): String? {
    val read = bitmap.getPixel(bitmap.width / 2, bitmap.height / 2)
    val want = ycbcr.argbThrough(coding.matrix, BT709, SRGB_TRANSFER, coding.fullRange)
    val off = channelsOff(read, want)
    if (off <= CODED_TOLERANCE) return null
    return "$what read ${read.hex()} where $coding gives ${want.hex()}, $off off. Readings: ${readings(ycbcr)}"
  }

  private fun codestreamMiss(
    what: String,
    bitmap: Bitmap,
    ycbcr: List<Int>,
    primaries: Int?,
    matrix: Int?,
    fullRange: Boolean,
  ): String? {
    codestreamConversion(primaries, matrix, fullRange)?.let { return miss(what, bitmap, ycbcr, it) }
    val read = bitmap.getPixel(bitmap.width / 2, bitmap.height / 2)
    val near =
      READINGS.firstOrNull { (m, full) ->
        channelsOff(read, ycbcr.argbThrough(m, BT709, SRGB_TRANSFER, full)) <= CODED_TOLERANCE
      }
    return near?.let { (m, full) ->
      "$what read ${read.hex()}, on ${Coding(m, full)}, where it should land on no matrix. Readings: ${readings(ycbcr)}"
    }
  }

  private fun codestreamMiss(
    what: String,
    bitmap: Bitmap,
    picture: HeicPicture,
  ): String? {
    val color = picture.vui.color
    return codestreamMiss(what, bitmap, picture.ycbcr, color?.primaries, color?.matrix, picture.vui.fullRange)
  }

  private fun codestreamConversion(
    primaries: Int?,
    matrix: Int?,
    fullRange: Boolean,
  ): Coding? {
    val sdk = Build.VERSION.SDK_INT
    val pairing = PAIRINGS.firstOrNull { sdk >= it.fromApi && it.holds(matrix, primaries) }
    val paired = pairing?.reads ?: BT601
    if (paired == BT709 && (sdk < WIDE_MATRIX_API || (sdk == WIDE_MATRIX_API && !fullRange))) return null
    val readsFullRange = sdk > WIDE_MATRIX_API || pairing != null
    return Coding(paired, decoderFullRange(fullRange && readsFullRange, sdk, avif = false))
  }

  private fun readings(ycbcr: List<Int>): String =
    READINGS.joinToString { (matrix, full) ->
      "${Coding(matrix, full)} ${ycbcr.argbThrough(matrix, BT709, SRGB_TRANSFER, full).hex()}"
    }

  private fun straight() = BitmapFactory.Options().apply { inPremultiplied = false }

  private fun hvcc(payload: ByteArray): ByteArray {
    val size = BOX_HEADER + payload.size
    val header = byteArrayOf((size ushr 24).toByte(), (size ushr 16).toByte(), (size ushr 8).toByte(), size.toByte())
    return header + "hvcC".encodeToByteArray() + payload
  }

  private fun String.hex(): ByteArray = chunked(2).map { it.toInt(HEX).toByte() }.toByteArray()

  private data class Coding(
    val matrix: Int,
    val fullRange: Boolean,
  ) {
    override fun toString(): String = "matrix $matrix ${if (fullRange) "full" else "limited"}"
  }

  private data class CodestreamPair(
    val matrix: Int,
    val primaries: Int,
  )

  private data class Pairing(
    val matrices: List<Int>,
    val primaries: List<Int>,
    val reads: Int,
    val fromApi: Int,
  ) {
    fun holds(
      statedMatrix: Int?,
      statedPrimaries: Int?,
    ): Boolean = statedMatrix in matrices && statedPrimaries in primaries

    override fun toString(): String = "matrices $matrices beside primaries $primaries"
  }

  private companion object {
    const val BT709 = 1
    const val UNSPECIFIED = 2
    const val BT470BG = 5
    const val BT601 = 6
    const val SMPTE_240 = 7
    const val BT2020 = 9
    const val HEIC_API = Build.VERSION_CODES.P

    const val HEIC_CODESTREAM_API = Build.VERSION_CODES.Q

    val MATRICES = listOf(0, BT709, UNSPECIFIED, 4, BT470BG, BT601, SMPTE_240, 8, BT2020, 10, 12, 14)
    val BT601_MATRICES = listOf(UNSPECIFIED, BT470BG, BT601)
    val BT601_PRIMARIES = listOf(BT470BG, BT601)

    val PAIRINGS =
      listOf(
        Pairing(listOf(BT709), listOf(BT709), reads = BT709, fromApi = HEIC_CODESTREAM_API),
        Pairing(listOf(BT2020), listOf(BT2020), reads = BT2020, fromApi = WIDE_MATRIX_API),
        Pairing(BT601_MATRICES, BT601_PRIMARIES, reads = BT601, fromApi = HEIC_API),
      )

    val CODESTREAM_PAIRS =
      listOf(
        CodestreamPair(BT709, BT709),
        CodestreamPair(BT709, UNSPECIFIED),
        CodestreamPair(BT709, BT601),
        CodestreamPair(BT601, BT709),
        CodestreamPair(BT2020, BT2020),
        CodestreamPair(BT2020, BT601),
        CodestreamPair(BT601, BT2020),
        CodestreamPair(BT601, BT601),
        CodestreamPair(BT470BG, BT470BG),
        CodestreamPair(UNSPECIFIED, BT601),
        CodestreamPair(UNSPECIFIED, UNSPECIFIED),
        CodestreamPair(SMPTE_240, BT601),
      )
    val READINGS = listOf(BT601, BT709, BT2020).flatMap { matrix -> listOf(matrix to true, matrix to false) }
    const val WIDE_MATRIX_API = 33

    const val SRGB_TRANSFER = 13
    const val FULL_RANGE = 0x80.toByte()
    const val CODED_TOLERANCE = 2
    const val HEX = 16
    const val BOX_HEADER = 8
    val YCBCR: List<Int> = ColorPictures.HEIC_NCLX_BT709_FULL.ycbcr
    const val HEIC_GRID_UNDECODED = "Android's HEIC decoder hands back no frame for a grid of the ColorPictures stills"
    const val HEIC_HD_UNDECODED = "Android's HEIC decoder hands back no frame for the 1280 by 768 HEIC still"
    val HD_SIZE = Size(1280, 768)

    const val HD_HVCC =
      "0103700000009000000000005df000fcfdf8f800000f03a00001001840010c01ffff03700000030090000003000003005dba0240" +
        "a10001002742010103700000030090000003000003005da002808030165ba924cae01000003e8000003e8080" +
        "a2000100064401c1718312"
    const val HD_SLICE =
      "000002992801af06718794edbb466c993262c58c61867ffff023ff21f9476f01d8453c86b0209d601f1120800000030000030000" +
        "03000003000003000003000003000003000003000003000003000003000003000003000003000003008b801c86ac55d000000300" +
        "0003000003000003000003000003000003000003000003000003000003000003000003000003000003000003000003000011f000" +
        "0003025c000003000003000003000003000003000003000003000003000003000003000003000003000003000003000003000003" +
        "00015900001c80000003000003000003000003000003000003000003000003000003000003000003000003000003000003000003" +
        "00005440000075800000030000030000030000030000030000030000030000030000030000030000030000030000030000030000" +
        "03004540000115000003000003000003000003000003000003000003000003000003000003000003000003000003000003000003" +
        "00060c00018e00000300000300000300000300000300000300000300000300000300000300000300000300000300000300000300" +
        "2d600002360000030000030000030000030000030000030000030000030000030000030000030000030000030000030000030097" +
        "80000274000003000003000003000003000003000003000003000003000003000003000003000003000003000003000003012300" +
        "02f0000003000003000003000003000003000003000003000003000003000003000003000003000003000003000003015f000310" +
        "000003000003000003000003000003000003000003000003000003000003000003000003000003000003000003020a0003340000" +
        "030000030000030000030000030000030000030000030000030000030000030000030000030000030000030222"
  }
}
