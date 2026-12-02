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

/**
 * What the ffmpeg effect lowering suites share: the lowering context a spec is lowered in, and the readers
 * that pick a filter out of the fragment it wrote.
 */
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

  // The animated lowering reads the overlay image's header, since the drawn size is the picture's
  // own scaled by the animation, so a test hands it real bytes rather than a path nothing opens.
  internal fun overlayImage(size: Size): ImageSource {
    val image = BufferedImage(size.width, size.height, BufferedImage.TYPE_INT_ARGB)
    val graphics = image.createGraphics()
    graphics.color = Color.WHITE
    graphics.fillRect(0, 0, size.width, size.height)
    graphics.dispose()

    return ImageSource.ofBytes(ByteArrayOutputStream().also { ImageIO.write(image, "png", it) }.toByteArray())
  }

  // The window, read off the node that carries it on the overlay's own branch. Nothing on the merge
  // gates the overlay any more, so a test asserting on one there would pass against an empty string.
  internal fun gateOf(fragment: FilterFragment): String =
    fragment.auxInputs
      .single()
      .chain
      .single { node -> node.name == "colorchannelmixer" && FilterArgument("aa", "0") in node.arguments }
      .render()
      .substringAfter("enable=")

  // The branch frames a window gate lets through at [rate], read off the bounds the graph carries. A
  // bound is compared against each frame's own time on the branch, so the first frame past it is the
  // first whose time reaches it.
  internal fun gatedFrames(
    fragment: FilterFragment,
    rate: FrameRate = FrameRate.of(RATE.toInt()),
  ): IntRange {
    val bounds = Regex("""gte\(t\\,([^)]+)\)\*lt\(t\\,([^)]+)\)""").find(gateOf(fragment)).shouldNotBeNull()
    val (open, shut) = bounds.destructured
    return ceil(open.toDouble() * rate.toDouble()).toInt() until ceil(shut.toDouble() * rate.toDouble()).toInt()
  }

  // The branch frames a window of [from] to [until] covers, on the branch's own clock at the rate
  // attributes() carries, for a span that opens on a slot.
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
    // The output frame rate the lowering samples an animation onto, matching what attributes() carries.
    const val RATE = 30.0

    // The overlay pictures the animated lowerings are measured against.
    val SQUARE = Size(64, 64)
    val WIDE = Size(200, 50)
  }
}
