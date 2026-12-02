package dev.jordond.filmstrip.ffmpeg

import dev.jordond.filmstrip.edit.TimeRange
import dev.jordond.filmstrip.edit.outputSlotsOf
import dev.jordond.filmstrip.effect.Attributes
import dev.jordond.filmstrip.effect.EffectResolution
import dev.jordond.filmstrip.effect.EffectSpec
import dev.jordond.filmstrip.effect.FilterArgument
import dev.jordond.filmstrip.effect.FilterFragment
import dev.jordond.filmstrip.effect.RenderApi
import dev.jordond.filmstrip.effect.RenderCapabilities
import dev.jordond.filmstrip.effect.RenderFeature
import dev.jordond.filmstrip.effects.BuiltInEffectResolver
import dev.jordond.filmstrip.ffmpeg.internal.lowering.render
import dev.jordond.filmstrip.geometry.NormalizedRect
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.ColorSpace
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.media.HdrTransfer
import dev.jordond.filmstrip.media.ImageSource
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.types.shouldBeInstanceOf
import java.awt.Color
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import javax.imageio.ImageIO
import kotlin.math.ceil
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

abstract class EffectLoweringCase {
  internal val resolver = BuiltInEffectResolver()

  internal fun fragmentOf(
    spec: EffectSpec,
    attributes: Attributes = attributes(),
  ): FilterFragment {
    val resolution = resolver.resolve(spec, capabilities(), attributes)
    resolution.shouldBeInstanceOf<EffectResolution.Resolved>()
    return resolution.effect.fragment
  }

  internal fun overlayImage(size: Size): ImageSource {
    val image = BufferedImage(size.width, size.height, BufferedImage.TYPE_INT_ARGB)
    val graphics = image.createGraphics()
    graphics.color = Color.WHITE
    graphics.fillRect(0, 0, size.width, size.height)
    graphics.dispose()

    return ImageSource.ofBytes(ByteArrayOutputStream().also { ImageIO.write(image, "png", it) }.toByteArray())
  }

  internal fun gateOf(fragment: FilterFragment): String =
    fragment.auxInputs
      .single()
      .chain
      .single { node -> node.name == "colorchannelmixer" && FilterArgument("aa", "0") in node.arguments }
      .render()
      .substringAfter("enable=")

  internal fun gatedFrames(
    fragment: FilterFragment,
    rate: FrameRate = FrameRate.of(RATE.toInt()),
  ): IntRange {
    val bounds = Regex("""gte\(t\\,([^)]+)\)\*lt\(t\\,([^)]+)\)""").find(gateOf(fragment)).shouldNotBeNull()
    val (open, shut) = bounds.destructured
    return ceil(open.toDouble() * rate.toDouble()).toInt() until ceil(shut.toDouble() * rate.toDouble()).toInt()
  }

  internal fun branchFrames(
    from: Duration,
    until: Duration,
  ): IntRange {
    val slots = outputSlotsOf(TimeRange.of(from, until), FrameRate.of(RATE.toInt()))
    return slots.first.toInt()..slots.last.toInt()
  }

  internal fun chainOf(
    spec: EffectSpec,
    attributes: Attributes = attributes(),
  ): String {
    val resolution = resolver.resolve(spec, capabilities(), attributes)
    resolution.shouldBeInstanceOf<EffectResolution.Resolved>()
    return resolution.effect.fragment.chain
      .render()
  }

  internal fun attributes(
    inputSize: Size = Size(1920, 1080),
    outputSize: Size = inputSize,
    hdrTransfer: HdrTransfer? = null,
    span: TimeRange = TimeRange.of(Duration.ZERO, 1.seconds),
    frameRate: FrameRate? = FrameRate.of(RATE.toInt()),
  ): Attributes =
    Attributes(
      inputSize = inputSize,
      outputSize = outputSize,
      layoutSize = inputSize,
      colorSpace = if (hdrTransfer == null) ColorSpace.Bt709 else ColorSpace.Bt2020,
      hdrTransfer = hdrTransfer,
      frameRate = frameRate,
      span = span,
      opaque = NormalizedRect.Full,
      previewClock = null,
      storedSize = inputSize,
    )

  internal fun capabilities(
    api: RenderApi = RenderApi.FilterGraph,
    features: Set<RenderFeature> = emptySet(),
  ): RenderCapabilities =
    RenderCapabilities(
      api = api,
      supportsFragmentShader = false,
      supportsComputeShader = false,
      supportsHdr = false,
      colorSpaces = setOf(ColorSpace.Bt709),
      maxTextureSize = 16_384,
      features = features,
    )

  internal companion object {
    const val RATE = 30.0

    val SQUARE = Size(64, 64)
    val WIDE = Size(200, 50)
  }
}
