package dev.jordond.filmstrip.effects.overlay

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ColorSpace
import android.os.Build
import dev.jordond.filmstrip.color.nearestReadable
import dev.jordond.filmstrip.color.pictureSrgbCodes
import dev.jordond.filmstrip.edit.TimeRange
import dev.jordond.filmstrip.effect.Attributes
import dev.jordond.filmstrip.effect.EffectResolution
import dev.jordond.filmstrip.effects.BuiltInEffectResolver
import dev.jordond.filmstrip.effects.UNKNOWN_HALF_FLOAT_SPACE
import dev.jordond.filmstrip.geometry.Corner
import dev.jordond.filmstrip.geometry.NormalizedRect
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.media.HdrTransfer
import dev.jordond.filmstrip.media.ImageSource
import dev.jordond.filmstrip.picture.pictureYcbcrCoding
import dev.jordond.filmstrip.test.CicpTag
import dev.jordond.filmstrip.test.HeifStills
import dev.jordond.filmstrip.test.OverlayPixels
import dev.jordond.filmstrip.test.ycbcrToRgb
import io.kotest.assertions.withClue
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.types.shouldBeInstanceOf
import org.junit.Assume.assumeTrue
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.test.Test
import kotlin.test.assertFailsWith
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

class HalfFloatCurveMediaTest {
  @Test
  fun aSixteenBitPictureDecodesIntoExtendedSrgbAndRastersOntoItsSamples() {
    val bitmap =
      ImageSource
        .ofOwnedBytes(PICTURE)
        .decode(context = null)
        .shouldNotBeNull()
        .bitmap

    bitmap.halfFloatCurve() shouldBe curveDecodedHere()
    assertSdrCodes(bitmap)
  }

  @Test
  fun beforeApi29AnExtendedSrgbRequestIsRefusedAndASixteenBitPictureLandsInLinearLight() {
    assumeTrue("This test pins API 26 to 28's decoder", Build.VERSION.SDK_INT < PREFERRED_EXTENDED_SRGB_API)
    val asked =
      BitmapFactory.Options().apply {
        inPreferredConfig = Bitmap.Config.RGBA_F16
        inPreferredColorSpace = ColorSpace.get(ColorSpace.Named.EXTENDED_SRGB)
      }

    val refusal =
      assertFailsWith<IllegalArgumentException> { BitmapFactory.decodeByteArray(PICTURE, 0, PICTURE.size, asked) }
    refusal.message.shouldNotBeNull() shouldContain "ICC parametric transfer function"
    val bitmap =
      ImageSource
        .ofOwnedBytes(PICTURE)
        .decode(context = null)
        .shouldNotBeNull()
        .bitmap
    bitmap.halfFloatCurve() shouldBe HalfFloatCurve.Linear
  }

  @Test
  fun aSixteenBitPictureDecodedIntoHalfFloatsKeepsItsDepth() {
    ImageSource
      .ofOwnedBytes(PICTURE)
      .decode(context = null)
      .shouldNotBeNull()
      .limits shouldBe emptyList()
  }

  @Test
  fun aTenBitAvifDecodesIntoHalfFloatsThatHoldItsTenBits() {
    assumeTenBitAvifDecodes()

    val picture = ImageSource.ofBytes(TEN_BIT_AVIF).decode(context = null).shouldNotBeNull()
    picture.bitmap.halfFloatCurve() shouldBe curveDecodedHere()
    picture.limits shouldBe emptyList()
    val codes = picture.bitmap.centreCodes()
    val want =
      TEN_BIT_YCBCR.let { (y, cb, cr) ->
        ycbcrToRgb(y, cb, cr, BT709, BT709_PRIMARIES, SRGB_TRANSFER, fullRange = true, bitDepth = 10)
      }
    val off = codes.indices.maxOf { abs(codes[it] - want[it]) }
    withClue("decoded $codes where its YCbCr gives ${want.toList()}") { (off <= ONE_CODE) shouldBe true }
    val between = codes.maxOf { abs(it - it.roundToInt()) }
    withClue("decoded $codes, every channel on an eight-bit code") { (between >= BETWEEN_CODES) shouldBe true }
  }

  @Test
  fun aTenBitAvifAtEachMatrixAndRangeLandsWhereItsDecoderLandsIt() {
    assumeTenBitAvifDecodes()
    val misses =
      listOf(BT709, FCC, BT601, SMPTE_240, YCGCO, BT2020, BT2020_CONSTANT, ICTCP).flatMap { matrix ->
        listOf(true, false).mapNotNull { full ->
          val file = tenBitAvif(CicpTag(BT709_PRIMARIES, SRGB_TRANSFER, matrix, full))
          tenBitMiss("matrix $matrix full range $full", file, file.ownConversion())
        }
      }

    withClue(misses.joinToString("\n")) { misses.isEmpty() shouldBe true }
  }

  @Test
  fun onApi34ATenBitBt709AvifAtLimitedRangeLandsThroughTheNearestMatrixAndSaysSo() {
    assumeTenBitAvifDecodes()
    assumeTrue("This test pins API 34's AVIF decoder", Build.VERSION.SDK_INT == Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
    val limited = tenBitAvif(CicpTag(BT709_PRIMARIES, SRGB_TRANSFER, BT709, false))
    val readable = readableMatrices(false, Build.VERSION_CODES.UPSIDE_DOWN_CAKE, avif = true, tenBit = true)
    val nearest =
      pictureYcbcrCoding(limited)
        .shouldNotBeNull()
        .reading
        .nearestReadable(readable)
        .shouldNotBeNull()
    val conversion = DecoderConversion(nearest.matrix, false, listOf(DecoderLimit.LandedThrough(avif = true, nearest)))

    (BT709 !in readable && nearest.withinBound) shouldBe true
    tenBitMiss("BT.709 limited", limited, conversion).shouldBeNull()
  }

  @Test
  fun onApi33ATenBitAvifHandsBackNoFrameAndItsOverlayIsRefusedByName() {
    assumeTrue("This test pins API 33's AVIF decoder", Build.VERSION.SDK_INT == TEN_BIT_API)
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(TEN_BIT_AVIF, 0, TEN_BIT_AVIF.size, bounds)
    bounds.outConfig shouldBe RGBA_1010102
    withClue(TEN_BIT_AVIF_UNDECODED) {
      BitmapFactory.decodeByteArray(TEN_BIT_AVIF, 0, TEN_BIT_AVIF.size).shouldBeNull()
    }

    val picture = ImageSource.ofBytes(TEN_BIT_AVIF).read(context = null).shouldBeInstanceOf<RefusedPicture>()
    picture.reason shouldBe DecoderRefusal.AvifTenBitNoFrame.message
    val overlay = ImageOverlay(ImageSource.ofBytes(TEN_BIT_AVIF), Corner.TopStart, 0f, OVERLAY_SCALE)
    val resolution = with(BuiltInEffectResolver()) { overlay.toOverlay(picture, ATTRIBUTES, ANY_SIDE) }
    resolution.shouldBeInstanceOf<EffectResolution.Unsupported>().message shouldBe
      DecoderRefusal.AvifTenBitNoFrame.message
  }

  @Test
  fun anOverlayDecodedIntoAnyOtherHalfFloatSpaceIsRefused() {
    val displayP3 = ColorSpace.get(ColorSpace.Named.DISPLAY_P3)
    val p3 = Bitmap.createBitmap(SIDE.width, SIDE.height, Bitmap.Config.RGBA_F16, true, displayP3)
    assumeTrue("This Android makes a half float bitmap in ${p3.colorSpace}", p3.colorSpace == displayP3)
    val overlay = ImageOverlay(ImageSource.ofBytes(PICTURE), Corner.TopStart, 0f, OVERLAY_SCALE)
    val picture = DecodedPicture(p3, color = null)

    val resolution = with(BuiltInEffectResolver()) { overlay.toOverlay(picture, ATTRIBUTES, ANY_SIDE) }

    resolution.shouldBeInstanceOf<EffectResolution.Unsupported>().message shouldBe UNKNOWN_HALF_FLOAT_SPACE
  }

  @Test
  fun aSixteenBitPictureDecodedIntoLinearLightRastersOntoItsSamples() {
    val options =
      BitmapFactory.Options().apply {
        inPremultiplied = false
        inPreferredConfig = Bitmap.Config.RGBA_F16
        inPreferredColorSpace = ColorSpace.get(ColorSpace.Named.LINEAR_EXTENDED_SRGB)
      }
    val linear = BitmapFactory.decodeByteArray(PICTURE, 0, PICTURE.size, options).shouldNotBeNull()
    assumeTrue("This Android decodes into ${linear.colorSpace} when asked for linear", linear.isLinear())

    linear.halfFloatCurve() shouldBe HalfFloatCurve.Linear
    assertSdrCodes(linear)
    val extended =
      ImageSource
        .ofOwnedBytes(PICTURE)
        .decode(context = null)
        .shouldNotBeNull()
        .bitmap
    val want = extended.rasterFor(HdrTransfer.Pq)
    val read = linear.rasterFor(HdrTransfer.Pq)
    read.hdrLuminance shouldBe want.hdrLuminance
    val off = channelsOff(read.bitmap.getPixel(1, 1), want.bitmap.getPixel(1, 1))
    withClue("the linear decode lands $off codes off the extended sRGB one on PQ") {
      (off <= HALF_FLOAT_CODES) shouldBe true
    }
  }

  @Test
  fun aHalfFloatBitmapInAnyOtherSpaceIsRefused() {
    val displayP3 = ColorSpace.get(ColorSpace.Named.DISPLAY_P3)
    val p3 = Bitmap.createBitmap(SIDE.width, SIDE.height, Bitmap.Config.RGBA_F16, true, displayP3)
    assumeTrue("This Android makes a half float bitmap in ${p3.colorSpace}", p3.colorSpace == displayP3)

    p3.halfFloatCurve() shouldBe HalfFloatCurve.Unknown
    assertFailsWith<IllegalStateException> { p3.rasterFor(transfer = null) }
  }

  private fun assertSdrCodes(bitmap: Bitmap) {
    val want = pictureSrgbCodes(null, ShortArray(TEXEL.size) { TEXEL[it].toShort() })[0]
    val read = bitmap.rasterFor(transfer = null).bitmap.getPixel(1, 1)
    val off = channelsOff(read, want)
    withClue("${bitmap.colorSpace} rastered ${read.hex()} where core gives ${want.hex()}") {
      (off <= HALF_FLOAT_CODES) shouldBe true
    }
  }

  private fun assumeTenBitAvifDecodes() {
    assumeTrue("Android's AVIF decoder hands back a ten-bit frame from API 34", Build.VERSION.SDK_INT > TEN_BIT_API)
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(TEN_BIT_AVIF, 0, TEN_BIT_AVIF.size, bounds)
    assumeTrue("This Android decodes a ten-bit AVIF to ${bounds.outConfig}", bounds.outConfig == RGBA_1010102)
  }

  private fun tenBitMiss(
    what: String,
    file: ByteArray,
    conversion: DecoderConversion?,
  ): String? {
    if (conversion.refused) return file.refusalMiss(what, conversion)
    checkNotNull(conversion)
    val picture = ImageSource.ofBytes(file).read(context = null)
    if (picture !is DecodedPicture) return "$what came to $picture"
    if (picture.limits != conversion.limits) return "$what reported ${picture.limits}, not ${conversion.limits}"
    val codes = picture.bitmap.centreCodes()
    val (y, cb, cr) = TEN_BIT_YCBCR
    val coding = checkNotNull(pictureYcbcrCoding(file)) { "$what has no YCbCr coding" }
    val want =
      ycbcrToRgb(y, cb, cr, conversion.matrix, coding.primaries, coding.transfer, conversion.fullRange, bitDepth = 10)
    val off = codes.indices.maxOf { abs(codes[it] - want[it]) }
    return if (off <= ONE_CODE) null else "$what decoded $codes where its YCbCr gives ${want.toList()}"
  }

  private fun curveDecodedHere(): HalfFloatCurve =
    if (Build.VERSION.SDK_INT >= PREFERRED_EXTENDED_SRGB_API) HalfFloatCurve.Srgb else HalfFloatCurve.Linear

  private fun Bitmap.centreCodes(): List<Float> {
    val read = getColor(width / 2, height / 2)
    return (0 until RGB).map { read.getComponent(it) * MAX_CODE }
  }

  private fun Bitmap.isLinear(): Boolean = colorSpace == ColorSpace.get(ColorSpace.Named.LINEAR_EXTENDED_SRGB)

  private companion object {
    val SIDE = Size(4, 4)

    val TEXEL = listOf(0x6000, 0x9A00, 0x3400, 0xFFFF)
    val PICTURE = OverlayPixels.sixteenBitPngOf(SIDE, TEXEL)
    const val HALF_FLOAT_CODES = 1
    const val RGB = 3
    const val BT709 = 1
    const val BT709_PRIMARIES = 1
    const val SRGB_TRANSFER = 13
    const val BT601 = 6
    const val BT2020 = 9
    const val FCC = 4
    const val SMPTE_240 = 7
    const val YCGCO = 8
    const val BT2020_CONSTANT = 10
    const val ICTCP = 14
    const val MAX_CODE = 255f

    const val ONE_CODE = 1f

    const val BETWEEN_CODES = 0.25f
    val RGBA_1010102: Bitmap.Config? = if (Build.VERSION.SDK_INT >= TEN_BIT_API) Bitmap.Config.RGBA_1010102 else null
    val TEN_BIT_YCBCR = listOf(526, 368, 733)
    const val TEN_BIT_API = Build.VERSION_CODES.TIRAMISU
    const val TEN_BIT_AVIF_UNDECODED = "Android's AVIF decoder on API 33 hands back no frame for a ten-bit AVIF"
    const val OVERLAY_SCALE = 0.2f

    const val ANY_SIDE = Int.MAX_VALUE
    val FRAME = Size(64, 64)
    val ATTRIBUTES =
      Attributes(
        inputSize = FRAME,
        outputSize = FRAME,
        layoutSize = FRAME,
        colorSpace = dev.jordond.filmstrip.media.ColorSpace.Bt709,
        hdrTransfer = null,
        frameRate = FrameRate.of(30),
        span = TimeRange.of(Duration.ZERO, 1.seconds),
        opaque = NormalizedRect.Full,
        previewClock = null,
        storedSize = FRAME,
      )

    const val TEN_BIT_AV1 = "0a0b02000005557ffc6af9c8403218100081020000000000800003402d101c97ffca72f6c242a8"
    const val TEN_BIT_AV1_CONFIGURATION = "81004c00"
    val TEN_BIT_AVIF = tenBitAvif(CicpTag(BT709_PRIMARIES, SRGB_TRANSFER, BT709, true))

    fun tenBitAvif(nclx: CicpTag): ByteArray =
      HeifStills.still(
        brand = "avif",
        itemType = "av01",
        configuration = box("av1C", TEN_BIT_AV1_CONFIGURATION.hex()),
        codestream = TEN_BIT_AV1.hex(),
        size = FRAME,
        nclx = nclx,
        bitDepth = 10,
      )

    private fun box(
      type: String,
      payload: ByteArray,
    ): ByteArray {
      val size = 8 + payload.size
      val header = byteArrayOf((size ushr 24).toByte(), (size ushr 16).toByte(), (size ushr 8).toByte(), size.toByte())
      return header + type.encodeToByteArray() + payload
    }

    private fun String.hex(): ByteArray = chunked(2).map { it.toInt(16).toByte() }.toByteArray()
  }
}
