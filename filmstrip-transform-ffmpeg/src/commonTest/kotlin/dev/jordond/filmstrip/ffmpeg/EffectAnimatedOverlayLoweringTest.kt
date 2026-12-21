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

class EffectAnimatedOverlayLoweringTest : EffectLoweringCase() {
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

  @Test
  fun `writes every alpha inside the sampler's range`() {
    val wild = OverlayAnimation { time -> OverlayFrame(opacity = if (time.elapsed < 500.milliseconds) -8f else 8f) }
    val spec = ImageOverlay(overlayImage(SQUARE), Corner.TopStart, animation = wild)

    val alphas = valuesOf(fragmentOf(spec, attributes(Size(640, 360))), "a")

    alphas.min() shouldBe 0.0
    alphas.max() shouldBe 1.0
  }

  @Test
  fun `holds both sides of a shrinking overlay at a pixel`() {
    val vanish = OverlayAnimation { time -> OverlayFrame(scale = 1f - (time.elapsed / 500.milliseconds).toFloat()) }
    val spec = ImageOverlay(overlayImage(WIDE), Corner.TopStart, animation = vanish)
    val fragment = fragmentOf(spec, attributes(Size(640, 360)))

    val widths = valuesOf(fragment, "w")
    val heights = valuesOf(fragment, "h")
    widths.min() shouldBe 1.0
    heights.min() shouldBe 1.0
    heights.max() shouldBe widths.max() / 4
  }

  @Test
  fun `writes a bottom corner off the drawn size`() {
    val slide = slideIn(OverlayOffset(0.25f, 0f), 1.seconds)
    val spec = ImageOverlay(overlayImage(SQUARE), Corner.BottomEnd, animation = slide)
    val fragment = fragmentOf(spec, attributes(Size(640, 360)))

    valuesOf(fragment, "x").first() shouldBe 658.0
    expressionOf(fragment, "y") shouldBe "218"
  }

  @Test
  fun `refuses an animated overlay it cannot measure`() {
    val spec =
      ImageOverlay(ImageSource.ofPath("/no/such/logo.png"), Corner.TopStart, animation = fade(inDuration = 1.seconds))

    val resolution = resolver.resolve(spec, capabilities(), attributes(Size(640, 360)))

    resolution.shouldBeInstanceOf<EffectResolution.Unsupported>()
    withClue(resolution.message) { resolution.message.contains("header") shouldBe true }
  }

  @Test
  fun `refuses an animated overlay with no frame rate`() {
    val spec = ImageOverlay(overlayImage(SQUARE), Corner.TopStart, animation = fade(inDuration = 1.seconds))

    val resolution = resolver.resolve(spec, capabilities(), attributes(Size(640, 360), frameRate = null))

    resolution.shouldBeInstanceOf<EffectResolution.Unsupported>()
    withClue(resolution.message) { resolution.message.contains("frame rate") shouldBe true }
  }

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

  private fun valuesOf(
    fragment: FilterFragment,
    option: String,
    rate: FrameRate = FrameRate.of(RATE.toInt()),
  ): List<Double> {
    val expression = expressionOf(fragment, option)
    return (0 until outputSlotOf(1.seconds, rate)).map { evaluateFrameTime(expression, it / rate.toDouble()) }
  }

  private fun opacityOf(opacity: Float): Double = String.format(Locale.ROOT, "%.6f", opacity).toDouble()

  private companion object {
    const val GRID_RATE = 25

    const val MIDWAY = 0.5
  }
}
