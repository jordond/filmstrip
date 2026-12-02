package dev.jordond.filmstrip.effects.color

import dev.jordond.filmstrip.edit.TimeRange
import dev.jordond.filmstrip.effect.Attributes
import dev.jordond.filmstrip.effect.EffectResolution
import dev.jordond.filmstrip.effect.EffectSpec
import dev.jordond.filmstrip.effect.FrameInfo
import dev.jordond.filmstrip.effect.RenderApi
import dev.jordond.filmstrip.effect.RenderCapabilities
import dev.jordond.filmstrip.effects.BuiltInEffectResolver
import dev.jordond.filmstrip.geometry.NormalizedRect
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.ColorSpace
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.media.HdrTransfer
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.FloatVar
import kotlinx.cinterop.UByteVar
import kotlinx.cinterop.allocArray
import kotlinx.cinterop.get
import kotlinx.cinterop.memScoped
import platform.CoreFoundation.CFStringRef
import platform.CoreGraphics.CGColorSpaceCreateWithName
import platform.CoreGraphics.CGColorSpaceRef
import platform.CoreGraphics.CGColorSpaceRelease
import platform.CoreGraphics.CGRectMake
import platform.CoreImage.CIColor
import platform.CoreImage.CIContext
import platform.CoreImage.CIImage
import platform.CoreImage.kCIFormatRGBA8
import platform.CoreImage.kCIFormatRGBAf
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalForeignApi::class)
abstract class CoreImageColorCase {
  internal val resolver = BuiltInEffectResolver()

  internal fun stepFor(
    spec: EffectSpec,
    transfer: HdrTransfer? = null,
  ) = resolver
    .resolve(
      spec,
      CAPABILITIES,
      attributes(transfer),
    ).shouldBeInstanceOf<EffectResolution.Resolved>()
    .effect.step

  internal fun flat(): CIImage = CIImage(color = COLOR).imageByCroppingToRect(RECT)

  internal fun flatIn(
    red: Float,
    green: Float,
    blue: Float,
    spaceName: CFStringRef?,
  ): CIImage = flatIn(red, green, blue, CGColorSpaceCreateWithName(spaceName))

  internal fun flatIn(
    red: Float,
    green: Float,
    blue: Float,
    space: CGColorSpaceRef?,
  ): CIImage {
    val color =
      checkNotNull(
        CIColor.colorWithRed(red.toDouble(), green.toDouble(), blue.toDouble(), alpha = 1.0, colorSpace = space),
      ) { "no color in $space" }
    CGColorSpaceRelease(space)

    return CIImage(color = color).imageByCroppingToRect(RECT)
  }

  internal fun read(
    image: CIImage,
    context: CIContext,
  ): List<Int> =
    memScoped {
      val rowBytes = FRAME_SIZE.width * BYTES_PER_PIXEL
      val pixels = allocArray<UByteVar>(rowBytes * FRAME_SIZE.height)
      val space = ColorSpace.Bt709.createCodeSpace()
      context.render(
        image = image,
        toBitmap = pixels,
        rowBytes = rowBytes.toLong(),
        bounds = RECT,
        format = kCIFormatRGBA8,
        colorSpace = space,
      )
      CGColorSpaceRelease(space)

      List(BYTES_PER_PIXEL) { channel -> pixels[channel].toInt() }
    }

  internal fun readLight(
    image: CIImage,
    context: CIContext,
    spaceName: CFStringRef? = null,
  ): FloatArray = readLight(image, context, spaceName?.let { CGColorSpaceCreateWithName(it) })

  internal fun readLight(
    image: CIImage,
    context: CIContext,
    space: CGColorSpaceRef?,
  ): FloatArray =
    memScoped {
      val rowBytes = FRAME_SIZE.width * BYTES_PER_PIXEL * Float.SIZE_BYTES
      val pixels = allocArray<FloatVar>(FRAME_SIZE.width * FRAME_SIZE.height * BYTES_PER_PIXEL)
      context.render(
        image = image,
        toBitmap = pixels,
        rowBytes = rowBytes.toLong(),
        bounds = RECT,
        format = kCIFormatRGBAf,
        colorSpace = space,
      )
      CGColorSpaceRelease(space)

      FloatArray(CHANNELS) { channel -> pixels[channel] }
    }

  internal fun attributes(transfer: HdrTransfer?): Attributes =
    Attributes(
      inputSize = FRAME_SIZE,
      outputSize = FRAME_SIZE,
      layoutSize = FRAME_SIZE,
      colorSpace = if (transfer == null) ColorSpace.Bt709 else ColorSpace.Bt2020,
      hdrTransfer = transfer,
      frameRate = FrameRate.of(30),
      span = SPAN,
      opaque = NormalizedRect.Full,
      previewClock = null,
      storedSize = FRAME_SIZE,
    )

  internal companion object {
    val FRAME_SIZE = Size(16, 16)
    val RECT = CGRectMake(0.0, 0.0, FRAME_SIZE.width.toDouble(), FRAME_SIZE.height.toDouble())
    val SPAN = TimeRange.of(Duration.ZERO, 4.seconds)
    val FRAME =
      FrameInfo(
        Attributes(
          inputSize = FRAME_SIZE,
          outputSize = FRAME_SIZE,
          layoutSize = FRAME_SIZE,
          colorSpace = ColorSpace.Bt709,
          hdrTransfer = null,
          frameRate = FrameRate.of(30),
          span = SPAN,
          opaque = NormalizedRect.Full,
          previewClock = null,
          storedSize = FRAME_SIZE,
        ),
        Duration.ZERO,
      )

    val COLOR = CIColor.colorWithRed(0.4, 0.6, 0.8)

    val MIXED =
      ColorMatrix(
        rr = 0.6f,
        rg = 0.3f,
        rBias = 0.05f,
        gg = 0.7f,
        gb = 0.2f,
        gBias = -0.05f,
        br = 0.25f,
        bb = 0.5f,
        bBias = 0.1f,
      )

    const val FIRMER = 1.5f
    const val HARSH = 4f
    const val MUTED = 0.5f
    const val VIVID = 1.5f
    const val HALF = 0.5f

    const val FULL = 255f
    const val CHANNELS = 3
    const val BYTES_PER_PIXEL = 4

    val CAPABILITIES =
      RenderCapabilities(
        api = RenderApi.Metal,
        supportsFragmentShader = true,
        supportsComputeShader = true,
        supportsHdr = true,
        colorSpaces = setOf(ColorSpace.Bt709, ColorSpace.Bt2020),
        maxTextureSize = 8_192,
        features = emptySet(),
      )
  }
}
