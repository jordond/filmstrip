@file:OptIn(ExperimentalWasmJsInterop::class)

package dev.jordond.filmstrip.webcodecs

import dev.jordond.filmstrip.color.ArgbColor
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

internal class OverlayPicture(
  val name: String,
  val bytes: ByteArray,
  val stored: StoredTexel?,
) {
  override fun toString(): String = name
}

internal object OverlayPictures {
  val PNG = Size(8, 8)
  val PIXELS = PNG.width * PNG.height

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

internal class OverlayCell(
  val picture: OverlayPicture,
  val spec: ImageOverlay,
  val opacity: Float,
  val color: PictureColor?,
  val stored: StoredTexel,
) {
  private val alpha: Float = (stored.srgbCodes(color) ushr ALPHA_SHIFT) / MAX_CODE.toFloat() * opacity

  val translucent: Boolean get() = alpha < 1f

  fun sdrCodes(fill: Int): IntArray {
    val over = AuthoredColors.channelsOf(stored.srgbCodes(color))
    val under = AuthoredColors.channelsOf(fill)
    return IntArray(3) { OverlayPixels.sourceOver(under[it], over[it], alpha) }
  }

  fun nits(fill: ArgbColor): FloatArray {
    val texel = stored.light(color)
    return OverlayPixels.hdrSourceOver(authoredHdrNits(fill), texel.copyOf(3), texel[3] * opacity)
  }

  fun presentedLevels(
    fill: ArgbColor,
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

  fun presented(
    fill: ArgbColor,
    asUntagged: Boolean = false,
    tiesUp: Boolean = false,
  ): IntArray = presentedLevels(fill, asUntagged, tiesUp).map { it.roundToInt() }.toIntArray()

  override fun toString(): String = "$picture at $opacity"
}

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

internal fun premultiplied(texels: FloatArray): FloatArray {
  val out = texels.copyOf()
  for (offset in out.indices step 4) {
    val light = compositorLightOf(out.copyOfRange(offset, offset + 3))
    repeat(3) { out[offset + it] = light[it] * out[offset + 3] }
  }
  return out
}

internal fun argbOf(codes: ByteArray): IntArray =
  IntArray(codes.size / 4) { index ->
    val channel = { at: Int -> codes[index * 4 + at].toInt() and 0xFF }
    (channel(3) shl 24) or (channel(0) shl 16) or (channel(1) shl 8) or channel(2)
  }

internal fun rgbaOf(argb: Int): List<Byte> = listOf(argb ushr 16, argb ushr 8, argb, argb ushr 24).map { it.toByte() }

internal fun midRangeCodes(): ByteArray =
  listOf(ColorPictures.TEXEL, AuthoredColors.MID_GREY.argb, AuthoredColors.MID_GREEN.argb)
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
