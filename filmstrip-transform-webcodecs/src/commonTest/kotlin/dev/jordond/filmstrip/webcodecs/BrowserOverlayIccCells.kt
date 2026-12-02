@file:OptIn(ExperimentalWasmJsInterop::class)

package dev.jordond.filmstrip.webcodecs

import dev.jordond.filmstrip.color.HDR_REFERENCE_WHITE_NITS
import dev.jordond.filmstrip.color.PictureColor
import dev.jordond.filmstrip.color.authoredHdrNits
import dev.jordond.filmstrip.color.pictureLight
import dev.jordond.filmstrip.color.pictureSrgbCodes
import dev.jordond.filmstrip.color.sdrSignalFromNits
import dev.jordond.filmstrip.edit.Clip
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.TimeRange
import dev.jordond.filmstrip.edit.Track
import dev.jordond.filmstrip.effect.Attributes
import dev.jordond.filmstrip.effect.EffectResolution
import dev.jordond.filmstrip.effect.OverlaySource
import dev.jordond.filmstrip.effect.RenderApi
import dev.jordond.filmstrip.effect.RenderCapabilities
import dev.jordond.filmstrip.effects.BuiltInEffectResolver
import dev.jordond.filmstrip.effects.overlay.ImageOverlay
import dev.jordond.filmstrip.geometry.Corner
import dev.jordond.filmstrip.geometry.NormalizedRect
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.ColorSpace
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.media.ImageSource
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.test.AuthoredColors
import dev.jordond.filmstrip.test.ColorPictures
import dev.jordond.filmstrip.test.IccPictures
import dev.jordond.filmstrip.test.OverlayPixels
import dev.jordond.filmstrip.webcodecs.internal.render.compositorLightOf
import dev.jordond.filmstrip.webcodecs.internal.render.straightCodesOf
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlin.js.ExperimentalWasmJsInterop
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.pow
import kotlin.math.round
import kotlin.math.roundToInt
import kotlin.test.fail
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/**
 * An overlay picture's bytes, and the codes or samples it stores when they are known ahead of decoding.
 *
 * @property name What the picture is called in a failure message.
 * @property bytes The picture's file.
 * @property stored The picture's stored texel, or null when only the browser's own decode can tell.
 */
internal class OverlayPicture(
  val name: String,
  val bytes: ByteArray,
  val stored: StoredTexel?,
) {
  override fun toString(): String = name
}

/**
 * Every picture the overlay tests draw, each painted one texel all over.
 *
 * The eight-bit ones are an untagged PNG, two PNGs at half alpha, a PNG per ICC profile and per other color
 * description, and the AVIFs. The sixteen-bit ones are the HDR PNGs and their samples written untagged.
 */
internal object OverlayPictures {
  val PNG = Size(8, 8)
  val PIXELS = PNG.width * PNG.height

  // Half alpha on the untagged texel and on Display P3's, which reach the compositor unpremultiplied.
  private val HALF_ALPHA_UNTAGGED = halfAlpha(ColorPictures.TEXEL)
  private val HALF_ALPHA_P3 = halfAlpha(IccPictures.DISPLAY_P3.texel)

  val PICTURES: List<OverlayPicture> =
    listOf(eightBit("untagged", OverlayPixels.pngOf(PNG, ColorPictures.TEXEL), ColorPictures.TEXEL)) +
      eightBit("half-alpha untagged", OverlayPixels.pngOf(PNG, HALF_ALPHA_UNTAGGED), HALF_ALPHA_UNTAGGED) +
      eightBit(
        "half-alpha iCCP ${IccPictures.DISPLAY_P3.name}",
        OverlayPixels.pngOf(PNG, HALF_ALPHA_P3, IccPictures.DISPLAY_P3.profile),
        HALF_ALPHA_P3,
      ) +
      IccPictures.ALL.map { eightBit("iCCP ${it.name}", it.pngOf(PNG), it.texel) } +
      ColorPictures.PNGS.map { eightBit(it.name, it.pngOf(PNG), it.texel) } +
      ColorPictures.AVIFS.map { OverlayPicture("AVIF ${it.name}", it.bytes(), stored = null) }

  // The HDR pictures' own samples, written with no color chunk at all.
  private val UNTAGGED_SAMPLES = ColorPictures.CICP_PQ.texel

  val SIXTEEN_BIT_PICTURES: List<OverlayPicture> =
    ColorPictures.HDR_PNGS.map { sixteenBit("sixteen-bit ${it.name}", it.pngOf(PNG), it.texel) } +
      sixteenBit("sixteen-bit untagged", OverlayPixels.sixteenBitPngOf(PNG, UNTAGGED_SAMPLES), UNTAGGED_SAMPLES)

  private fun halfAlpha(argb: Int): Int = (argb and 0x00FFFFFF) or (HALF_ALPHA shl ALPHA_SHIFT)

  private fun eightBit(
    name: String,
    bytes: ByteArray,
    argb: Int,
  ) = OverlayPicture(name, bytes, StoredTexel.EightBit(argb))

  private fun sixteenBit(
    name: String,
    bytes: ByteArray,
    samples: List<Int>,
  ) = OverlayPicture(name, bytes, StoredTexel.SixteenBit(samples))
}

/**
 * The one texel a test picture is painted with, as the picture stores it before any color conversion.
 *
 * Either form answers through the shared functions, so an expected code is never copied in by hand.
 */
internal sealed interface StoredTexel {
  fun srgbCodes(color: PictureColor?): Int

  fun light(color: PictureColor?): FloatArray

  class EightBit(
    private val argb: Int,
  ) : StoredTexel {
    override fun srgbCodes(color: PictureColor?): Int = pictureSrgbCodes(color, intArrayOf(argb)).single()

    override fun light(color: PictureColor?): FloatArray = pictureLight(color, intArrayOf(argb))
  }

  class SixteenBit(
    val samples: List<Int>,
  ) : StoredTexel {
    private val rgba = ShortArray(samples.size) { samples[it].toShort() }

    override fun srgbCodes(color: PictureColor?): Int = pictureSrgbCodes(color, rgba).single()

    override fun light(color: PictureColor?): FloatArray = pictureLight(color, rgba)
  }
}

/**
 * One picture drawn at one opacity over a fill, with the texel it stores and the color its bytes describe.
 *
 * Each reading the tests compare against is worked out here from the shared functions.
 */
internal class OverlayCell(
  val picture: OverlayPicture,
  val spec: ImageOverlay,
  val opacity: Float,
  val color: PictureColor?,
  val stored: StoredTexel,
) {
  // The texel's own alpha and the overlay's opacity together.
  private val alpha: Float = (stored.srgbCodes(color) ushr ALPHA_SHIFT) / MAX_CODE.toFloat() * opacity

  /**
   * Whether the picture is blended with the fill under it rather than covering it.
   *
   * A texel short of opaque blends, and so does an opacity under one.
   */
  val translucent: Boolean get() = alpha < 1f

  /**
   * The sRGB codes the picture lands on over [fill], blended on the frame's own codes by its alpha and the opacity.
   */
  fun sdrCodes(fill: Int): IntArray {
    val over = AuthoredColors.channelsOf(stored.srgbCodes(color))
    val under = AuthoredColors.channelsOf(fill)
    return IntArray(3) { OverlayPixels.sourceOver(under[it], over[it], alpha) }
  }

  /**
   * The light the picture lands on over [fill], blended in linear display light by its alpha and the opacity.
   */
  fun nits(fill: Int): FloatArray {
    val texel = stored.light(color)
    return OverlayPixels.hdrSourceOver(authoredHdrNits(fill), texel.copyOf(3), texel[3] * opacity)
  }

  /**
   * The eight-bit codes a kept grade's preview shows for the picture over [fill], before they are rounded.
   *
   * Every buffer on the way holds half floats: the overlay's premultiplied texel, the fill the frame is cleared to and
   * the blend of the two. Each is rounded to its nearest half float here as it is stored, a tie going up when [tiesUp]
   * is set and to even otherwise, then the blend is clamped at reference white and put through the SDR display curve.
   * [asUntagged] reads the stored texel as though the picture carried no color, which is where a compositor that
   * dropped [color] would put it.
   */
  fun presentedLevels(
    fill: Int,
    asUntagged: Boolean = false,
    tiesUp: Boolean = false,
  ): DoubleArray {
    val texel = stored.light(if (asUntagged) null else color)
    val light = compositorLightOf(texel.copyOf(3))
    val under = compositorLightOf(authoredHdrNits(fill))
    val texelAlpha = halfFloat(texel[3], tiesUp)
    val alpha = texelAlpha * opacity
    return DoubleArray(3) {
      val straight = halfFloat(light[it] * texel[3], tiesUp) / texelAlpha
      val held = halfFloat(straight * alpha + halfFloat(under[it], tiesUp) * (1f - alpha), tiesUp)
      sdrSignalFromNits(held.toDouble() * HDR_REFERENCE_WHITE_NITS).coerceAtMost(1.0) * MAX_CODE
    }
  }

  /**
   * [presentedLevels] rounded to the codes the preview's eight-bit canvas holds.
   *
   * Takes the same arguments and reads the same buffers.
   */
  fun presented(
    fill: Int,
    asUntagged: Boolean = false,
    tiesUp: Boolean = false,
  ): IntArray = presentedLevels(fill, asUntagged, tiesUp).map { it.roundToInt() }.toIntArray()

  override fun toString(): String = "$picture at $opacity"
}

/**
 * [value] rounded to its nearest IEEE 754 half float, the way a float lands in an RGBA16F texel.
 *
 * A half float keeps eleven significant bits, so its step is the value's power of two over 1024, and never smaller
 * than 2^-24 where the format runs out of exponent. Every value here is far inside the largest half float. A value
 * exactly halfway between two half floats goes to the larger one when [tiesUp] is set and to the even one otherwise.
 */
internal fun halfFloat(
  value: Float,
  tiesUp: Boolean = false,
): Float {
  if (value == 0f || !value.isFinite()) return value
  val magnitude = abs(value.toDouble())
  val exponent = ((magnitude.toRawBits() ushr DOUBLE_MANTISSA_BITS).toInt() and DOUBLE_EXPONENT_MASK) - DOUBLE_BIAS
  val step = 2.0.pow(exponent.coerceAtLeast(HALF_MIN_EXPONENT) - HALF_MANTISSA_BITS)
  val steps = magnitude / step
  val rounded = (if (tiesUp) floor(steps + 0.5) else round(steps)) * step
  return (if (value < 0f) -rounded else rounded).toFloat()
}

/**
 * The packed ARGB codes at the middle of the overlay the browser resolver makes of [bytes], decoded with no color
 * conversion.
 *
 * They are read back through a WebGL2 framebuffer the way the compositor reads a raster, so an AVIF Chrome lands
 * through another matrix than its own is read the way it is drawn.
 */
internal suspend fun decodedCodeOf(bytes: ByteArray): Int {
  val spec = ImageOverlay(ImageSource.ofBytes(bytes), Corner.TopStart)
  val resolver = BuiltInEffectResolver()
  resolver.prepare(Composition(listOf(Track(listOf(Clip(MediaSource.ofUri(READ_CLIP), effects = listOf(spec)))))))
  val effect =
    when (val resolution = resolver.resolve(spec, READ_CAPABILITIES, READ_ATTRIBUTES)) {
      is EffectResolution.Resolved -> resolution.effect
      is EffectResolution.Degraded -> resolution.effect
      else -> fail("the overlay did not resolve: $resolution")
    }
  val overlay = effect.overlay.shouldNotBeNull()
  val (width, height) = overlay.size.width to overlay.size.height
  val data = straightCodesOf(overlay.source.shouldBeInstanceOf<OverlaySource.Image>().image, overlay.size)
  val offset = ((height / 2) * width + width / 2) * 4

  fun code(at: Int): Int = data[at].toInt() and 0xFF
  return (code(offset + 3) shl 24) or (code(offset) shl 16) or (code(offset + 1) shl 8) or code(offset + 2)
}

/**
 * Straight [texels] as the compositor uploads them on a kept grade.
 *
 * Each is held where [compositorLightOf] puts its light, then multiplied by its alpha.
 */
internal fun premultiplied(texels: FloatArray): FloatArray {
  val out = texels.copyOf()
  for (offset in out.indices step 4) {
    val light = compositorLightOf(out.copyOfRange(offset, offset + 3))
    repeat(3) { out[offset + it] = light[it] * out[offset + 3] }
  }
  return out
}

/**
 * Straight RGBA codes, four bytes a texel, packed into ARGB ints.
 *
 * The inverse of [rgbaOf].
 */
internal fun argbOf(codes: ByteArray): IntArray =
  IntArray(codes.size / 4) { index ->
    val channel = { at: Int -> codes[index * 4 + at].toInt() and 0xFF }
    (channel(3) shl 24) or (channel(0) shl 16) or (channel(1) shl 8) or channel(2)
  }

/**
 * A packed ARGB int as the four RGBA bytes a texture is uploaded with.
 *
 * The inverse of [argbOf].
 */
internal fun rgbaOf(argb: Int): List<Byte> = listOf(argb ushr 16, argb ushr 8, argb, argb ushr 24).map { it.toByte() }

/**
 * Three texels of straight RGBA codes whose channels sit well inside the range.
 *
 * A conversion that only held at black and white would miss them.
 */
internal fun midRangeCodes(): ByteArray =
  listOf(ColorPictures.TEXEL, AuthoredColors.MID_GREY, AuthoredColors.MID_GREEN)
    .flatMap { argb -> AuthoredColors.channelsOf(argb) + (argb ushr 24) }
    .map { it.toByte() }
    .toByteArray()

private val READ_FRAME = Size(1280, 720)

private val READ_CAPABILITIES =
  RenderCapabilities(
    api = RenderApi.WebGl,
    supportsFragmentShader = true,
    supportsComputeShader = false,
    supportsHdr = false,
    colorSpaces = setOf(ColorSpace.Bt709),
    maxTextureSize = 4_096,
    features = emptySet(),
  )

private val READ_ATTRIBUTES =
  Attributes(
    inputSize = READ_FRAME,
    outputSize = READ_FRAME,
    layoutSize = READ_FRAME,
    colorSpace = ColorSpace.Bt709,
    hdrTransfer = null,
    frameRate = FrameRate.of(30),
    span = TimeRange.of(Duration.ZERO, 10.seconds),
    opaque = NormalizedRect.Full,
    previewClock = null,
    storedSize = READ_FRAME,
  )

private const val READ_CLIP = "blob:clip"

private const val MAX_CODE = 255.0
private const val ALPHA_SHIFT = 24
private const val HALF_ALPHA = 0x80
private const val DOUBLE_MANTISSA_BITS = 52
private const val DOUBLE_EXPONENT_MASK = 0x7FF
private const val DOUBLE_BIAS = 1023
private const val HALF_MANTISSA_BITS = 10
private const val HALF_MIN_EXPONENT = -14
