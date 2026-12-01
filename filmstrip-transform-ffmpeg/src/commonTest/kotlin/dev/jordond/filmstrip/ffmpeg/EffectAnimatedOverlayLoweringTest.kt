package dev.jordond.filmstrip.ffmpeg

import dev.jordond.filmstrip.edit.TimeRange
import dev.jordond.filmstrip.edit.outputSlotOf
import dev.jordond.filmstrip.edit.outputSlotTime
import dev.jordond.filmstrip.effect.EffectResolution
import dev.jordond.filmstrip.effect.FilterFragment
import dev.jordond.filmstrip.effect.WINDOW_CLOCK
import dev.jordond.filmstrip.effects.overlay.ImageOverlay
import dev.jordond.filmstrip.effects.overlay.OverlayAnimation
import dev.jordond.filmstrip.effects.overlay.OverlayFrame
import dev.jordond.filmstrip.effects.overlay.OverlayOffset
import dev.jordond.filmstrip.effects.overlay.fade
import dev.jordond.filmstrip.effects.overlay.frameAt
import dev.jordond.filmstrip.effects.overlay.slideIn
import dev.jordond.filmstrip.geometry.Corner
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.media.ImageSource
import dev.jordond.filmstrip.test.evaluateFrameTime
import io.kotest.assertions.withClue
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import java.util.Locale
import kotlin.test.Test
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/**
 * Animated overlays lowered onto the graph: what each property and the alpha hold on every output frame, and
 * the frame a window opens on.
 */
class EffectAnimatedOverlayLoweringTest : EffectLoweringCase() {
  // A windowed overlay that is animated as well carries both, on nodes of their own: the gate sits after the fade, and
  // zeroing the alpha outside the window leaves what the fade writes inside it alone.
  @Test
  fun `gates an animated overlay's window as well as fading it`() {
    val spec =
      ImageOverlay(
        image = overlayImage(SQUARE),
        corner = Corner.TopStart,
        visibleDuring = TimeRange.of(200.milliseconds, 800.milliseconds),
        animation = fade(inDuration = 200.milliseconds),
      )

    val fragment = fragmentOf(spec, attributes(Size(640, 360)))

    gatedFrames(fragment) shouldBe branchFrames(200.milliseconds, 800.milliseconds)
    fragment.auxInputs
      .single()
      .chain
      .map { it.name } shouldBe listOf("scale", "format", "format", "geq", "format", "colorchannelmixer")
  }

  // Each frame reads the value sampled at its own slot, and a property only reads the clock where its value moves, so
  // a fade keys the alpha on the frame and writes the size and the position as the one value each holds.
  @Test
  fun `samples an animated overlay onto the output frame grid`() {
    val spec = ImageOverlay(overlayImage(SQUARE), Corner.TopStart, animation = fade(inDuration = 1.seconds))
    val attributes = attributes(Size(640, 360))
    val fragment = fragmentOf(spec, attributes)

    valuesOf(fragment, "a").forEachIndexed { index, written ->
      val sampled =
        spec
          .frameAt(
            outputSlotTime(index.toLong(), FrameRate.of(RATE.toInt())),
            attributes.span,
          ).shouldNotBeNull()
      withClue("frame $index") { written shouldBe opacityOf(sampled.opacity) }
    }
    valuesOf(fragment, "a").distinct().size shouldBe 30
    expressionOf(fragment, "w") shouldBe "128"
    expressionOf(fragment, "x") shouldBe "14"
  }

  // A clip's branch counts its frames from the output slot its span opens on. A span opening at 20 ms
  // at 25 fps opens on the slot at 40 ms, already inside a window opening at 30 ms, so the branch's
  // first frame is gated open, faded, and sampled at its own slot's time. Counting from the span's
  // exact start instead reads that frame as 10 ms in, ahead of the window.
  @Test
  fun `counts a clip's frames from the slot its span opens on`() {
    val window = TimeRange.of(30.milliseconds, 530.milliseconds)
    val spec =
      ImageOverlay(
        overlayImage(SQUARE),
        Corner.TopStart,
        visibleDuring = window,
        animation = fade(inDuration = 200.milliseconds),
      )
    val span = TimeRange.of(20.milliseconds, 1_020.milliseconds)
    val opens = outputSlotTime(outputSlotOf(span.start, FrameRate.of(GRID_RATE)), FrameRate.of(GRID_RATE))
    withClue("the span's first slot at $opens is ahead of the window") { (opens >= window.start) shouldBe true }

    val fragment = fragmentOf(spec, attributes(Size(640, 360), span = span, frameRate = FrameRate.of(GRID_RATE)))

    gatedFrames(fragment, FrameRate.of(GRID_RATE)).first shouldBe 0
    val sampled = spec.frameAt(opens, span).shouldNotBeNull().opacity
    valuesOf(fragment, "a", FrameRate.of(GRID_RATE)).first() shouldBe opacityOf(sampled)
  }

  // Where the span's start and the window's edge both sit on the same side of half a slot, counting
  // from the span's slot and from its exact start read the same frame.
  @Test
  fun `opens a window on the same frame either way where both edges round alike`() {
    val window = TimeRange.of(500.milliseconds, 900.milliseconds)
    val spec =
      ImageOverlay(
        overlayImage(SQUARE),
        Corner.TopStart,
        visibleDuring = window,
        animation = fade(inDuration = 200.milliseconds),
      )
    val span = TimeRange.of(30.milliseconds, 1_030.milliseconds)
    val landed = outputSlotOf(window.start, FrameRate.of(GRID_RATE))
    withClue("the window's slot sits ahead of it") {
      (outputSlotTime(landed, FrameRate.of(GRID_RATE)) >= window.start) shouldBe
        true
    }
    val frame = (landed - outputSlotOf(span.start, FrameRate.of(GRID_RATE))).toInt()

    val fragment = fragmentOf(spec, attributes(Size(640, 360), span = span, frameRate = FrameRate.of(GRID_RATE)))
    val faded = valuesOf(fragment, "a", FrameRate.of(GRID_RATE))
    val opening = spec.frameAt(outputSlotTime(landed, FrameRate.of(GRID_RATE)), span).shouldNotBeNull().opacity
    val next = spec.frameAt(outputSlotTime(landed + 1, FrameRate.of(GRID_RATE)), span).shouldNotBeNull().opacity

    gatedFrames(fragment, FrameRate.of(GRID_RATE)).first shouldBe frame
    withClue("the fade opens on the window's first frame") { faded[frame] shouldBe opacityOf(opening) }
    faded[frame + 1] shouldBe opacityOf(next)
  }

  // A preview opens the overlay's branch wherever the scrub landed rather than at the top, and every value is read off
  // the frame's own time, so a frame part way through the fade reads its own value. The probe is the middle of the
  // fade: at either end the value a restarted branch would read agrees anyway.
  @Test
  fun `reads what every property holds part way through a run`() {
    val spec = ImageOverlay(overlayImage(SQUARE), Corner.TopStart, animation = fade(inDuration = 1.seconds))
    val attributes = attributes(Size(640, 360))
    val fragment = fragmentOf(spec, attributes)
    val frame = (MIDWAY * RATE).toInt()

    val sampled = spec.frameAt(MIDWAY.seconds, attributes.span).shouldNotBeNull().opacity
    valuesOf(fragment, "a")[frame] shouldBe opacityOf(sampled)
    listOf("w", "h", "x", "y").forEach { option ->
      valuesOf(fragment, option)[frame] shouldBe valuesOf(fragment, option).first()
    }
  }

  // The values are the shared sampler's, which has already folded the authored opacity into them, so nothing on the
  // branch applies the authored opacity a second time.
  @Test
  fun `writes the alpha the shared sampler answers`() {
    val fade = fade(inDuration = 1.seconds)
    val spec = ImageOverlay(overlayImage(SQUARE), Corner.TopStart, opacity = 0.5f, animation = fade)
    val attributes = attributes(Size(640, 360))

    val fragment = fragmentOf(spec, attributes)

    fragment.auxInputs
      .single()
      .chain
      .none { it.name == "colorchannelmixer" } shouldBe true
    valuesOf(fragment, "a").forEachIndexed { index, written ->
      val sampled =
        spec
          .frameAt(
            outputSlotTime(index.toLong(), FrameRate.of(RATE.toInt())),
            attributes.span,
          ).shouldNotBeNull()
      written shouldBe opacityOf(sampled.opacity)
    }
  }

  // An animated overlay is drawn by expressions in the graph itself, so it writes no file and names no filter.
  @Test
  fun `draws an animated overlay with no sidecar and no named filter`() {
    val spec = ImageOverlay(overlayImage(SQUARE), Corner.TopStart, animation = fade(inDuration = 1.seconds))

    val fragment = fragmentOf(spec, attributes(Size(640, 360)))

    fragment.sidecars shouldBe emptyList()
    fragment.merge!!.name shouldBe "overlay"
    fragment.auxInputs
      .single()
      .chain
      .none { it.name.contains('@') || it.name == "sendcmd" } shouldBe true
  }

  // The shared sampler holds an opacity in 0f..1f, so nothing an animation answers reaches the graph outside it.
  @Test
  fun `writes every alpha inside the sampler's range`() {
    val wild = OverlayAnimation { time -> OverlayFrame(opacity = if (time.elapsed < 500.milliseconds) -8f else 8f) }
    val spec = ImageOverlay(overlayImage(SQUARE), Corner.TopStart, animation = wild)

    val alphas = valuesOf(fragmentOf(spec, attributes(Size(640, 360))), "a")

    alphas.min() shouldBe 0.0
    alphas.max() shouldBe 1.0
  }

  // scale refuses a zero dimension, and the shared placement holds each side at a pixel. Both
  // sides are written, so the shorter one of a picture that is not square cannot round to nothing
  // while the longer one still has pixels left.
  @Test
  fun `holds both sides of a shrinking overlay at a pixel`() {
    val vanish = OverlayAnimation { time -> OverlayFrame(scale = 1f - (time.elapsed / 500.milliseconds).toFloat()) }
    val spec = ImageOverlay(overlayImage(WIDE), Corner.TopStart, animation = vanish)
    val fragment = fragmentOf(spec, attributes(Size(640, 360)))

    val widths = valuesOf(fragment, "w")
    val heights = valuesOf(fragment, "h")
    widths.min() shouldBe 1.0
    heights.min() shouldBe 1.0
    // The picture is four times as wide as it is tall, so the height is the side that reaches the
    // floor first and the one an aspect-derived height would have rounded away.
    heights.max() shouldBe widths.max() / 4
  }

  // The position comes out of the shared placement: the offset moves the frame anchor, and the
  // point inside the overlay that a bottom trailing corner holds is its own far corner, so both
  // sides of the drawn size come off the anchor.
  @Test
  fun `writes a bottom corner off the drawn size`() {
    val slide = slideIn(OverlayOffset(0.25f, 0f), 1.seconds)
    val spec = ImageOverlay(overlayImage(SQUARE), Corner.BottomEnd, animation = slide)
    val fragment = fragmentOf(spec, attributes(Size(640, 360)))

    // 640 less a 14 pixel margin is 626, plus a quarter of the frame is 786, less the 128 the
    // overlay is drawn at. The vertical anchor is 346 less the same 128.
    valuesOf(fragment, "x").first() shouldBe 658.0
    expressionOf(fragment, "y") shouldBe "218"
  }

  // The image is measured, not guessed, so a picture this process cannot open is refused by name
  // rather than lowered against a size that was never read.
  @Test
  fun `refuses an animated overlay it cannot measure`() {
    val spec =
      ImageOverlay(ImageSource.of("/no/such/logo.png"), Corner.TopStart, animation = fade(inDuration = 1.seconds))

    val resolution = resolver.resolve(spec, capabilities(), attributes(Size(640, 360)))

    resolution.shouldBeInstanceOf<EffectResolution.Unsupported>()
    withClue(resolution.message) { resolution.message.contains("header") shouldBe true }
  }

  // The animation is sampled onto the output frame grid, so a composition that resolved no rate has
  // nothing to sample it onto and says so rather than drawing the overlay still.
  @Test
  fun `refuses an animated overlay with no frame rate`() {
    val spec = ImageOverlay(overlayImage(SQUARE), Corner.TopStart, animation = fade(inDuration = 1.seconds))

    val resolution = resolver.resolve(spec, capabilities(), attributes(Size(640, 360), frameRate = null))

    resolution.shouldBeInstanceOf<EffectResolution.Unsupported>()
    withClue(resolution.message) { resolution.message.contains("frame rate") shouldBe true }
  }

  // The expression one property of an animated overlay is written as: x and y on the merge, with the window clock of
  // an export, w and h on the scale that draws the picture, and a on the fade's alpha.
  private fun expressionOf(
    fragment: FilterFragment,
    option: String,
  ): String {
    val chain = fragment.auxInputs.single().chain
    return when (option) {
      "x", "y" -> {
        fragment.merge!!
          .arguments
          .first { it.key == option }
          .value
          .replace(WINDOW_CLOCK, "0")
      }
      "w", "h" -> {
        chain
          .first { it.name == "scale" }
          .arguments
          .first { it.key == option }
          .value
      }
      else -> {
        chain
          .single { it.name == "geq" }
          .arguments
          .first { it.key == "a" }
          .value
          .removePrefix("alpha(X,Y)*(")
          .removeSuffix(")")
      }
    }
  }

  // What one property reads on each branch frame of a one second span at rate, in order, the way ffmpeg reads the
  // expression off each frame's own time.
  private fun valuesOf(
    fragment: FilterFragment,
    option: String,
    rate: FrameRate = FrameRate.of(RATE.toInt()),
  ): List<Double> {
    val expression = expressionOf(fragment, option)
    return (0 until outputSlotOf(1.seconds, rate)).map { evaluateFrameTime(expression, it / rate.toDouble()) }
  }

  // An opacity as the graph writes it, to the six decimals the sampler's values are written to.
  private fun opacityOf(opacity: Float): Double = String.format(Locale.ROOT, "%.6f", opacity).toDouble()

  private companion object {
    // The rate the grid tests sample at, whose 40 ms slot puts a half slot on a whole millisecond.
    const val GRID_RATE = 25

    // Half way through a one second run, which is where a value a restarted branch would read differs
    // from the one the run holds there.
    const val MIDWAY = 0.5
  }
}
