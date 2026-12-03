package dev.jordond.filmstrip.effects.overlay

import android.graphics.BitmapFactory
import android.graphics.ColorSpace
import android.os.Build
import dev.jordond.filmstrip.color.YcbcrCoding
import dev.jordond.filmstrip.color.YcbcrReading
import dev.jordond.filmstrip.color.nearestReadable
import dev.jordond.filmstrip.media.ImageSource
import dev.jordond.filmstrip.picture.heif.RestatedColor
import dev.jordond.filmstrip.picture.heif.RestatedHeif
import dev.jordond.filmstrip.picture.heif.heifWithRestatedColor
import dev.jordond.filmstrip.picture.pictureYcbcrCoding
import dev.jordond.filmstrip.picture.withColorDescriptionsHidden
import dev.jordond.filmstrip.test.AvifColorPictures
import dev.jordond.filmstrip.test.AvifPicture
import dev.jordond.filmstrip.test.ColorPictures
import dev.jordond.filmstrip.test.landedRgb
import io.kotest.assertions.withClue
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import org.junit.Assume.assumeTrue
import kotlin.test.Test

class AvifDecoderMatrixMediaTest {
  @Test
  fun everyAvifDecodesWhereItsDecoderLandsIt() {
    assumeAvifDecodes()
    val misses = STILLS.mapNotNull { still -> arrival("$still", still.bytes(), still.ycbcr, conversionOf(still)) }

    withClue(misses.joinToString("\n")) { misses.isEmpty() shouldBe true }
  }

  @Test
  fun everyMatrixLandsWhereThisApiLevelLandsItAndNamesItsLimit() {
    assumeAvifDecodes()
    val misses =
      PAINTED.flatMap { still ->
        MATRICES.flatMap { matrix ->
          listOf(true, false).filter { it || still != EDGE }.mapNotNull { full ->
            val file = recording(still, matrix, full)
            arrival("$still as matrix $matrix ${range(full)}", file, still.ycbcr, file.ownConversion())
          }
        }
      }

    withClue(misses.joinToString("\n")) { misses.isEmpty() shouldBe true }
  }

  @Test
  fun beforeApi33EveryAvifLandsThroughBt601AtLimitedRangeAndSaysSo() {
    assumeAvifDecodes()
    assumeTrue("Android's AVIF decoder reads the codestream from API 33", Build.VERSION.SDK_INT < WIDE_MATRIX_API)
    val stills =
      listOf(
        Triple("BT.709 full", recording(FLAT, BT709, true), 2),
        Triple("BT.2020 limited", recording(FLAT, BT2020, false), 1),
        Triple("BT.601 full", recording(FLAT, BT601, true), 1),
        Triple("BT.601 limited", recording(FLAT, BT601, false), 0),
        Triple("no nclx", UNDESCRIBED.bytes(), 1),
      )
    val misses =
      stills.mapNotNull { (what, file, limits) ->
        val conversion = checkNotNull(file.ownConversion()) { "$what has no conversion" }
        val ycbcr = if (what == "no nclx") UNDESCRIBED.ycbcr else FLAT.ycbcr
        "$what lands through ${conversion.matrix} ${range(conversion.fullRange)} with ${conversion.limits}"
          .takeIf { conversion.matrix != BT601 || conversion.fullRange || conversion.limits.size != limits }
          ?: arrival(what, file, ycbcr, conversion)
      }

    withClue(misses.joinToString("\n")) { misses.isEmpty() shouldBe true }
  }

  @Test
  fun onApi33ABt709AvifAtLimitedRangeLandsThroughTheNearestMatrixAndOneWithoutAnNclxAsItsCodestreamStates() {
    assumeAvifDecodes()
    assumeTrue("This test pins API 33's AVIF decoder", Build.VERSION.SDK_INT == WIDE_MATRIX_API)
    val limited = recording(FLAT, BT709, false)
    val readable = readableMatrices(false, WIDE_MATRIX_API, avif = true, tenBit = false)
    val nearest = checkNotNull(reading(limited).nearestReadable(readable))
    val misses =
      listOfNotNull(
        arrival(
          "BT.709 limited",
          limited,
          FLAT.ycbcr,
          DecoderConversion(nearest.matrix, false, listOf(DecoderLimit.LandedThrough(avif = true, nearest))),
        ),
        arrival("BT.709 full", recording(FLAT, BT709, true), FLAT.ycbcr, DecoderConversion(BT709, true, emptyList())),
        arrival(
          "no nclx",
          UNDESCRIBED.bytes(),
          UNDESCRIBED.ycbcr,
          DecoderConversion(BT601, undescribedRange(), emptyList()),
        ),
      )

    withClue(misses.joinToString("\n")) { misses.isEmpty() shouldBe true }
  }

  @Test
  fun fromApi33ToApi35AnFccOrSmpte240AvifLandsThroughTheNearestMatrixAndSaysSo() {
    assumeAvifDecodes()
    val sdk = Build.VERSION.SDK_INT
    assumeTrue("Android's AVIF decoder reads FCC and SMPTE 240M from API 36", sdk in WIDE_MATRIX_API until MORE_API)
    val misses =
      listOf(FCC, SMPTE_240).flatMap { matrix ->
        listOf(true, false).mapNotNull { full ->
          val file = recording(FLAT, matrix, full)
          val conversion = checkNotNull(file.ownConversion())
          val limit = conversion.limits.singleOrNull() as? DecoderLimit.LandedThrough
          val short = limit == null || !limit.nearest.withinBound
          "matrix $matrix ${range(full)} reports ${conversion.limits}".takeIf { short }
            ?: arrival("matrix $matrix ${range(full)}", file, FLAT.ycbcr, conversion)
        }
      }

    withClue(misses.joinToString("\n")) { misses.isEmpty() shouldBe true }
  }

  @Test
  fun fromApi34EveryBt709AvifLandsAsItsNclxGives() {
    assumeAvifDecodes()
    assumeTrue("Android's AVIF decoder reads every BT.709 AVIF from API 34", Build.VERSION.SDK_INT > WIDE_MATRIX_API)
    val misses =
      listOf(true, false).mapNotNull { full ->
        val conversion = DecoderConversion(BT709, full, emptyList())
        arrival("BT.709 ${range(full)}", recording(FLAT, BT709, full), FLAT.ycbcr, conversion)
      }

    withClue(misses.joinToString("\n")) { misses.isEmpty() shouldBe true }
  }

  @Test
  fun fromApi36AnFccSmpte240OrFullRangeYcgcoAvifLandsAsItsNclxGives() {
    assumeAvifDecodes()
    assumeTrue("Android's AVIF decoder reads FCC and SMPTE 240M from API 36", Build.VERSION.SDK_INT >= MORE_API)
    val readings = listOf(FCC to true, FCC to false, SMPTE_240 to true, SMPTE_240 to false, YCGCO to true)
    val misses =
      readings.mapNotNull { (matrix, full) ->
        val conversion = DecoderConversion(matrix, full, emptyList())
        arrival("matrix $matrix ${range(full)}", recording(FLAT, matrix, full), FLAT.ycbcr, conversion)
      }

    withClue(misses.joinToString("\n")) { misses.isEmpty() shouldBe true }
  }

  @Test
  fun fromApi37ASmpte240OrYcgcoAvifLandsThroughBt601UnlessItDecodesIntoHalfFloats() {
    val sdk = Build.VERSION.SDK_INT
    assumeTrue("Android's AVIF decoder reads SMPTE 240M and YCgCo into every bitmap on API 36", sdk > MORE_API)
    val misses =
      listOf(SMPTE_240 to true, SMPTE_240 to false, YCGCO to true).flatMap { (matrix, full) ->
        val handed = recording(FLAT, matrix, full).forAndroidDecoder(sdk).bytes
        val what = "matrix $matrix ${range(full)}"
        listOfNotNull(
          stillMiss("$what into eight bits", handed, BT601 to full),
          stillMiss("$what into half floats", handed, matrix to full, halfFloats = true),
        )
      }

    withClue(misses.joinToString("\n")) { misses.isEmpty() shouldBe true }
  }

  @Test
  fun fromApi33AnAvifLandsThroughItsNclxMatrixOnlyOnApi36() {
    val sdk = Build.VERSION.SDK_INT
    assumeTrue("Android's AVIF decoder reads the codestream from API 33", sdk >= WIDE_MATRIX_API)
    val misses =
      listOf(true, false).flatMap { full ->
        val bt709 = restatedAsBt601(recording(FLAT, BT709, full))
        val bt2020Constant = restatedAsBt601(recording(FLAT, BT2020_CONSTANT, full))
        val viaNclx = sdk >= MORE_API
        val bt601 = (BT601 to full).takeUnless { viaNclx }
        listOfNotNull(
          stillMiss("nclx BT.709, codestream BT.601 ${range(full)}", bt709, (if (viaNclx) BT709 else BT601) to full),
          stillMiss("nclx matrix 10, codestream BT.601 ${range(full)}", bt2020Constant, bt601),
        )
      }

    withClue(misses.joinToString("\n")) { misses.isEmpty() shouldBe true }
  }

  @Test
  fun everyPictureWithoutAnNclxLandsAsItsCodestreamSaysUnlessItsLimitIsNamed() {
    assumeAvifDecodes()
    val avifs =
      AvifColorPictures.CODESTREAM_COLOR_AVIFS
        .filter { it.nclx == null }
        .map { Triple(it.name, it.bytes(), it.ycbcr) }
    val heics =
      ColorPictures.CODESTREAM_COLOR_HEICS.filter { it.nclx == null }.map { Triple(it.name, it.bytes(), it.ycbcr) }
    val misses =
      (avifs + heics).mapNotNull { (still, bytes, ycbcr) ->
        val conversion = checkNotNull(bytes.conversionHere()) { "$still has no conversion" }
        val stated = landedRgb(bytes, ycbcr).fold(0xFF) { argb, code -> (argb shl 8) or code }
        val lands = ycbcr.argbThrough(conversion.matrix, conversion.fullRange, bytes)
        arrival(still, bytes, ycbcr, conversion)
          ?: "$still lands on ${lands.hex()} where core says ${stated.hex()}".takeIf {
            conversion.limits.isEmpty() && channelsOff(lands, stated) > CODED_TOLERANCE
          }
      }

    withClue(misses.joinToString("\n")) { misses.isEmpty() shouldBe true }
  }

  @Test
  fun aPqCodestreamWithoutAnNclxLandsOnItsStoredCodes() {
    assumeAvifDecodes()
    val still = AvifColorPictures.AVIF_CODESTREAM_PQ_LIMITED
    val file = still.bytes()
    val conversion = checkNotNull(file.conversionHere()) { "$still has no conversion" }
    val handed = pictureYcbcrCoding(file.forAndroidDecoder(Build.VERSION.SDK_INT).bytes)?.codestream
    withClue("$still reaches the decoder as $handed") { handed?.transfer shouldBe PQ_TRANSFER }
    val picture = ImageSource.ofBytes(file).read(context = null)
    val decoded = withClue("$still came to $picture") { picture.shouldBeInstanceOf<DecodedPicture>() }
    val space = decoded.bitmap.colorSpace

    withClue("$still decoded into $space") { space shouldBe ColorSpace.get(ColorSpace.Named.SRGB) }
    arrival("$still", file, still.ycbcr, conversion).shouldBeNull()
  }

  @Test
  fun anIdentityAvifIsRefusedPastTheBound() {
    assumeAvifDecodes()
    val misses =
      AvifColorPictures.NCLX_IDENTITY_AVIFS.mapNotNull { still ->
        val file = still.bytes()
        val coding = checkNotNull(pictureYcbcrCoding(file))
        val sdk = Build.VERSION.SDK_INT
        val readable = readableMatrices(coding.fullRange, sdk, avif = true, tenBit = false)
        val landedFullRange = coding.fullRange && sdk >= WIDE_MATRIX_API
        val nearest = checkNotNull(coding.reading.nearestReadable(readable, coding.fullRange, landedFullRange))
        val want = pastBound(avif = true, nearest)
        val conversion = file.ownConversion()
        "$still lands with ${conversion?.refusal}, not $want".takeIf {
          nearest.withinBound ||
            conversion?.refusal != want
        }
          ?: file.refusalMiss("$still", conversion)
      }

    withClue(misses.joinToString("\n")) { misses.isEmpty() shouldBe true }
  }

  private fun assumeAvifDecodes() {
    assumeTrue("Android decodes AVIF from API 31", Build.VERSION.SDK_INT >= Build.VERSION_CODES.S)
  }

  private fun conversionOf(still: AvifPicture): DecoderConversion? {
    if (still.nclx == null) return checkNotNull(still.bytes().conversionHere())
    return still.bytes().ownConversion()
  }

  private fun reading(file: ByteArray): YcbcrReading = checkNotNull(pictureYcbcrCoding(file)).reading

  private fun undescribedRange(): Boolean = checkNotNull(pictureYcbcrCoding(UNDESCRIBED.bytes())).fullRange

  private fun arrival(
    what: String,
    file: ByteArray,
    ycbcr: List<Int>,
    conversion: DecoderConversion?,
  ): String? {
    if (conversion.refused) return file.refusalMiss(what, conversion)
    checkNotNull(conversion)
    val picture = ImageSource.ofBytes(file).read(context = null)
    if (picture !is DecodedPicture) return "$what came to $picture"
    if (picture.limits != conversion.limits) return "$what reported ${picture.limits}, not ${conversion.limits}"
    val read = picture.bitmap.getPixel(picture.bitmap.width / 2, picture.bitmap.height / 2)
    val want = ycbcr.argbThrough(conversion.matrix, conversion.fullRange, file)
    val off = channelsOff(read, want)
    if (off <= CODED_TOLERANCE) return null
    val readings =
      READINGS.joinToString { (matrix, full) ->
        "$matrix ${range(full)} ${ycbcr.argbThrough(matrix, full, file).hex()}"
      }
    return "$what read ${read.hex()} where ${conversion.matrix} ${range(conversion.fullRange)} gives ${want.hex()}, " +
      "$off off. Readings: $readings"
  }

  private fun recording(
    still: AvifPicture,
    matrix: Int,
    full: Boolean,
  ): ByteArray {
    val file = still.bytes()
    val nclx = String(file, Charsets.ISO_8859_1).indexOf("nclx") + 4
    val fields = byteArrayOf(0, BT709.toByte(), 0, SRGB_TRANSFER, 0, matrix.toByte(), if (full) FULL_RANGE else 0)
    return file.also { fields.copyInto(it, nclx) }
  }

  private fun restatedAsBt601(file: ByteArray): ByteArray {
    val described = file.withColorDescriptionsHidden(keepNclxPrimaries = true)
    val restated = heifWithRestatedColor(described) { _, _, _ -> RestatedColor(BT601, BT601) }
    return restated.shouldBeInstanceOf<RestatedHeif.Restated>().bytes.withColorDescriptionsHidden()
  }

  private fun stillMiss(
    what: String,
    file: ByteArray,
    lands: Pair<Int, Boolean>?,
    halfFloats: Boolean = false,
  ): String? {
    val options = BitmapFactory.Options().apply { inPremultiplied = false }
    if (halfFloats) options.preferHalfFloats()
    val bitmap = BitmapFactory.decodeByteArray(file, 0, file.size, options)
    if (lands == null) return bitmap?.let { "$what handed back a frame where it should hand back none" }
    bitmap ?: return "$what handed back no frame"
    val read = bitmap.getPixel(bitmap.width / 2, bitmap.height / 2)
    val want = FLAT.ycbcr.argbThrough(lands.first, lands.second, file)
    val off = channelsOff(read, want)
    return "$what read ${read.hex()} where ${lands.first} ${range(lands.second)} gives ${want.hex()}, $off off"
      .takeIf { off > CODED_TOLERANCE }
  }

  private fun range(full: Boolean): String = if (full) "full" else "limited"

  private companion object {
    const val BT709 = 1
    const val FCC = 4
    const val BT601 = 6
    const val SMPTE_240 = 7
    const val YCGCO = 8
    const val BT2020 = 9
    const val BT2020_CONSTANT = 10
    const val WIDE_MATRIX_API = 33
    const val MORE_API = 36
    const val SRGB_TRANSFER: Byte = 13
    const val FULL_RANGE = 0x80.toByte()
    const val CODED_TOLERANCE = 2
    const val PQ_TRANSFER = 16

    val MATRICES = listOf(0, BT709, 2, FCC, 5, BT601, SMPTE_240, YCGCO, BT2020, 10, 12, 14)
    val READINGS = listOf(BT601, BT709, BT2020).flatMap { matrix -> listOf(matrix to true, matrix to false) }
    val FLAT: AvifPicture = ColorPictures.NCLX_BT709_LIMITED
    val UNDESCRIBED: AvifPicture = ColorPictures.PROFILE_DISPLAY_P3
    val EDGE: AvifPicture = ColorPictures.NCLX_BT709_FULL_EDGE_CHROMA
    val PAINTED = listOf(ColorPictures.NCLX_DISPLAY_P3, FLAT, EDGE)
    val STILLS = ColorPictures.AVIFS + EDGE
  }
}
