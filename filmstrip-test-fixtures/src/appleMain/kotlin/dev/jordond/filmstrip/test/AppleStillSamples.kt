package dev.jordond.filmstrip.test

import dev.jordond.filmstrip.color.NearestMatrix
import dev.jordond.filmstrip.color.YcbcrReading
import dev.jordond.filmstrip.color.evaluator
import dev.jordond.filmstrip.color.nearestReadable
import dev.jordond.filmstrip.color.rgbMatrix
import dev.jordond.filmstrip.color.ycbcrReading
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.roundToInt

public object AppleStillSamples {
  public const val TOLERANCE: Float = 0.5f

  public class UnmeasuredDecode(
    message: String,
  ) : AssertionError(message)

  public inline fun missOrUnmeasured(check: () -> String?): String? =
    try {
      check()
    } catch (unmeasured: UnmeasuredDecode) {
      unmeasured.message
    }

  public val BT709_MATRIX_OTHER_PRIMARIES: List<HeicPicture> =
    listOf(
      ColorPictures.HEIC_NCLX_DISPLAY_P3_PRIMARIES_BT709_MATRIX,
      HeicPicture(
        "HEIC nclx unspecified primaries, BT.709 matrix",
        CicpTag(UNSPECIFIED, UNSPECIFIED, BT709, true),
        profile = null,
        ColorPictures.HEIC_NCLX_BT709_FULL.ycbcr,
      ),
    )

  public val UNREAD_MATRIX: HeicPicture =
    HeicPicture(
      "HEIC nclx SMPTE 240M matrix",
      CicpTag(BT709, SRGB_TRANSFER, SMPTE_240M, true),
      profile = null,
      ColorPictures.HEIC_NCLX_BT709_FULL.ycbcr,
    )

  public fun landed(
    still: HeicPicture,
    read: ShortArray? = null,
  ): List<ShortArray> = landed(still, read, ApplePlatform.current())

  internal fun landed(
    still: HeicPicture,
    read: ShortArray?,
    platform: ApplePlatform,
  ): List<ShortArray> {
    val nclx = requireNotNull(still.nclx) { "$still has no nclx to land" }
    val landed =
      requireNotNull(decoderMatrix(nclx, unsubsampled = false, EIGHT_BITS)) { "$still is refused before decoding" }
    val stated = CicpTag(nclx.primaries, nclx.transfer, landed.matrix, nclx.fullRange)
    return of(HeicPicture(still.name, stated, still.profile, still.ycbcr, still.vui, still.slice), read, platform)
  }

  public fun of(
    still: AvifPicture,
    read: ShortArray? = null,
  ): List<ShortArray> = of(still, read, ApplePlatform.current())

  internal fun of(
    still: AvifPicture,
    read: ShortArray?,
    platform: ApplePlatform,
  ): List<ShortArray> {
    if (platform == ApplePlatform.Iphone) unmeasured(still.name, read, platform)
    if (still.bitDepth > EIGHT_BITS) return twelveBit(checkNotNull(still.nclx), heic = false, read, platform)
    return listOf(roundedDecode(still.ycbcr, colorOf(still.nclx), still.nclx?.fullRange ?: true))
  }

  public fun twelveBit(
    nclx: CicpTag,
    heic: Boolean,
    read: ShortArray? = null,
  ): List<ShortArray> = twelveBit(nclx, heic, read, ApplePlatform.current())

  internal fun twelveBit(
    nclx: CicpTag,
    heic: Boolean,
    read: ShortArray?,
    platform: ApplePlatform,
  ): List<ShortArray> {
    require(nclx.matrix in TWELVE_BIT_MATRICES) { "matrix ${nclx.matrix} has no twelve-bit decode measured on Apple" }
    if (platform == ApplePlatform.Iphone) unmeasured("The twelve-bit still with nclx $nclx", read, platform)
    val landed = decoderMatrix(nclx, unsubsampled = false, TWELVE_BITS) ?: return emptyList()
    if (heic && !nclx.fullRange) return emptyList()
    val (y, cb, cr) = AvifColorPictures.TWELVE_BIT_YCBCR
    val codes = ycbcrToRgb(y, cb, cr, landed.matrix, nclx.primaries, nclx.transfer, nclx.fullRange, TWELVE_BITS)
    return listOf(wholeCodeTexel(codes))
  }

  public val TWELVE_BIT_MATRICES: List<Int> = (0..15).toList()

  public val READABLE_MATRICES: Set<Int> = setOf(0, 1, 2, 5, 6, 9)

  public val EVALUATED_DEPTHS: Set<Int> = setOf(8, 10)

  public fun decoderMatrix(
    nclx: CicpTag,
    unsubsampled: Boolean,
    bitDepth: Int,
  ): NearestMatrix? {
    if (nclx.matrix == IDENTITY && !unsubsampled) return null
    val evaluated = unsubsampled && bitDepth in EVALUATED_DEPTHS
    val readable = if (evaluated && nclx.fullRange) READABLE_MATRICES else READABLE_MATRICES - IDENTITY
    val nearest = ycbcrReading(nclx.matrix, nclx.primaries, nclx.transfer).nearestReadable(readable)
    return nearest?.takeIf { it.withinBound }
  }

  public fun evaluated(
    nclx: CicpTag,
    bitDepth: Int,
    ycbcr: List<Int>,
  ): ShortArray {
    val (y, cb, cr) = ycbcr
    val reading = ycbcrReading(nclx.matrix, nclx.primaries, nclx.transfer)
    val rgb = reading.evaluator(bitDepth, nclx.fullRange).rgb(y, cb, cr)
    return ShortArray(CHANNELS) { if (it < rgb.size) (rgb[it] * MAX_SAMPLE).roundToInt().toShort() else OPAQUE }
  }

  public fun of(
    still: HeicPicture,
    read: ShortArray? = null,
  ): List<ShortArray> = of(still, read, ApplePlatform.current())

  internal fun of(
    still: HeicPicture,
    read: ShortArray?,
    platform: ApplePlatform,
  ): List<ShortArray> = heicDecodes(still, heicDecode(still, asWritten = false), read, platform)

  public fun of(
    still: HeifPicture,
    read: ShortArray? = null,
  ): List<ShortArray> =
    when (still) {
      is AvifPicture -> of(still, read)
      is HeicPicture -> of(still, read)
    }

  public fun asWritten(
    still: HeicPicture,
    read: ShortArray? = null,
  ): List<ShortArray> = asWritten(still, read, ApplePlatform.current())

  internal fun asWritten(
    still: HeicPicture,
    read: ShortArray?,
    platform: ApplePlatform,
  ): List<ShortArray> {
    val nclx = still.nclx
    val limitedUnderFullNclx = nclx != null && nclx.fullRange && still.vui.videoSignalType && !still.vui.fullRange
    if (limitedUnderFullNclx) unmeasured("$still handed over as written", read, platform)
    return heicDecodes(still, heicDecode(still, asWritten = true), read, platform)
  }

  public fun imageIoRead(bytes: ByteArray): ShortArray =
    imageIoCentre(bytes).map { (it * EIGHT_BIT_STEP).toShort() }.toShortArray()

  internal fun rounded(
    still: HeicPicture,
    asWritten: Boolean,
  ): ShortArray = roundedReading(heicDecode(still, asWritten))

  internal fun heicDecode(
    still: HeicPicture,
    asWritten: Boolean,
  ): HeicDecode {
    val nclx = still.nclx
    val full = if (nclx == null || asWritten) still.vui.fullRange else nclx.fullRange
    return HeicDecode(still.ycbcr, colorOf(nclx), full)
  }

  private fun heicDecodes(
    still: HeicPicture,
    decode: HeicDecode,
    read: ShortArray?,
    platform: ApplePlatform,
  ): List<ShortArray> =
    when (platform) {
      ApplePlatform.MacOs -> withinDrift(decode).narrowedTo(read)
      ApplePlatform.Simulator -> listOf(roundedDecode(decode.ycbcr, decode.color, decode.full))
      ApplePlatform.Iphone -> unmeasured(still.name, read, platform)
    }

  internal fun unroundedReading(decode: HeicDecode): List<Double> {
    val (y, cb, cr) = decode.ycbcr
    return decode.color.weights
      .evaluator(EIGHT_BITS, decode.full)
      .rgb(y, cb, cr)
      .map { it * MAX_CODE }
  }

  internal fun wholeCodeTexel(codes: IntArray): ShortArray =
    ShortArray(CHANNELS) { if (it < codes.size) (codes[it] * EIGHT_BIT_STEP).toShort() else OPAQUE }

  private fun withinDrift(decode: HeicDecode): List<ShortArray> {
    val rounded = roundedReading(decode)
    val (reds, greens, blues) =
      unroundedReading(decode).map { code ->
        val low = ceil(code - WHOLE_CODE_DRIFT).toInt().coerceAtLeast(0)
        val high = floor(code + WHOLE_CODE_DRIFT).toInt().coerceAtMost(MAX_CODE)
        (low..high).toList()
      }
    val box =
      reds.flatMap { red ->
        greens.flatMap { green -> blues.map { blue -> wholeCodeTexel(intArrayOf(red, green, blue)) } }
      }
    return listOf(rounded) + box.filterNot { it.contentEquals(rounded) }
  }

  internal fun roundedReading(decode: HeicDecode): ShortArray {
    val codes = unroundedReading(decode).map { it.roundToInt() }
    return wholeCodeTexel(codes.toIntArray())
  }

  private fun List<ShortArray>.narrowedTo(read: ShortArray?): List<ShortArray> {
    if (read == null) return this
    val landed =
      filter { decode ->
        (0 until RGB).all { abs(eightBitCode(decode[it]) - eightBitCode(read[it])) <= TOLERANCE }
      }
    return landed.ifEmpty { this }
  }

  private fun eightBitCode(sample: Short): Float = (sample.toInt() and SAMPLE_MASK) / EIGHT_BIT_STEP.toFloat()

  private fun unmeasured(
    still: String,
    read: ShortArray?,
    platform: ApplePlatform,
  ): Nothing =
    throw UnmeasuredDecode(
      "$still decoded to ${read?.toList()} on ${platform.label}, where Apple's decode of it is unmeasured. Record " +
        "this beside the macOS and simulator decodes as this one's own",
    )

  private fun roundedDecode(
    ycbcr: List<Int>,
    color: StillColor,
    full: Boolean,
  ): ShortArray =
    (reading(ycbcr, color, full).map { (it * MAX_CODE).roundToInt() / MAX_CODE.toDouble() } + 1.0)
      .map { (it * MAX_SAMPLE).roundToInt().toShort() }
      .toShortArray()

  private fun reading(
    ycbcr: List<Int>,
    color: StillColor,
    full: Boolean,
  ): List<Double> {
    val weights = color.weights
    val linear = checkNotNull(weights.rgbMatrix(EIGHT_BITS, full))
    val stretch = if (full) MAX_CODE / COREVIDEO_FULL_CHROMA else 1.0
    val (y, cb, cr) = ycbcr
    val (red, green, blue) = linear.rgb(y.toDouble(), cb.toDouble(), cr.toDouble()).toList()
    val luma = weights.kr * red + (1 - weights.kr - weights.kb) * green + weights.kb * blue
    return listOf(red, green, blue).map { (luma + (it - luma) * stretch).coerceIn(0.0, 1.0) }
  }

  private fun colorOf(nclx: CicpTag?): StillColor {
    val matrix = nclx?.matrix ?: BT601
    val primaries = nclx?.primaries ?: UNSPECIFIED
    val transfer = nclx?.transfer ?: UNSPECIFIED
    val reading = ycbcrReading(matrix, primaries, transfer)
    val unmeasured = "Apple's decode under matrix $matrix is unmeasured, only matrices read with Kr and Kb alone are"
    require(matrix !in COLOR_READING_MATRICES) { unmeasured }
    require(reading is YcbcrReading.KrKb) { unmeasured }
    return StillColor(matrix, primaries, transfer, reading)
  }

  internal class HeicDecode(
    val ycbcr: List<Int>,
    val color: StillColor,
    val full: Boolean,
  )

  internal class StillColor(
    val matrix: Int,
    val primaries: Int,
    val transfer: Int,
    val weights: YcbcrReading.KrKb,
  )

  private const val BT601 = 6
  private const val EIGHT_BITS = 8
  private const val TWELVE_BITS = 12

  private const val IDENTITY = 0
  private const val BT709 = 1
  private const val UNSPECIFIED = 2
  private const val SRGB_TRANSFER = 13
  private const val SMPTE_240M = 7
  private const val CHANNELS = 4
  private const val RGB = 3
  internal const val MAX_CODE = 255
  private const val MAX_SAMPLE = 65535.0
  internal const val EIGHT_BIT_STEP = 257
  internal const val SAMPLE_MASK = 0xFFFF
  private const val OPAQUE: Short = -1

  private val COLOR_READING_MATRICES = setOf(10, 12, 13)

  private const val COREVIDEO_FULL_CHROMA = 254.0

  internal const val WHOLE_CODE_DRIFT: Double = 1.39
}
