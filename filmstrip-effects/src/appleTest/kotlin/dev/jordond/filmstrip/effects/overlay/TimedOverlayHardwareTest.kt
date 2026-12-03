package dev.jordond.filmstrip.effects.overlay

import dev.jordond.filmstrip.color.ArgbColor
import dev.jordond.filmstrip.edit.TimeRange
import dev.jordond.filmstrip.effect.CoreImageEffect
import dev.jordond.filmstrip.effect.FrameInfo
import dev.jordond.filmstrip.effects.overlay.OverlayFixtures.BASELINE
import dev.jordond.filmstrip.effects.overlay.OverlayFixtures.CHANNELS
import dev.jordond.filmstrip.effects.overlay.OverlayFixtures.FRAME
import dev.jordond.filmstrip.effects.overlay.OverlayFixtures.FRAME_RECT
import dev.jordond.filmstrip.effects.overlay.OverlayFixtures.RASTER
import dev.jordond.filmstrip.effects.overlay.OverlayFixtures.SPAN
import dev.jordond.filmstrip.effects.overlay.OverlayFixtures.at
import dev.jordond.filmstrip.effects.overlay.OverlayFixtures.decodeHex
import dev.jordond.filmstrip.effects.overlay.OverlayFixtures.pixels
import dev.jordond.filmstrip.effects.overlay.OverlayFixtures.stepFor
import dev.jordond.filmstrip.effects.renderingContext
import dev.jordond.filmstrip.geometry.Corner
import dev.jordond.filmstrip.media.ImageSource
import dev.jordond.filmstrip.style.TextStyle
import io.kotest.assertions.withClue
import io.kotest.matchers.floats.plusOrMinus
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeSameInstanceAs
import io.kotest.matchers.types.shouldNotBeSameInstanceAs
import kotlinx.cinterop.ExperimentalForeignApi
import platform.CoreImage.CIColor
import platform.CoreImage.CIContext
import platform.CoreImage.CIImage
import kotlin.math.abs
import kotlin.test.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalForeignApi::class)
class TimedOverlayHardwareTest {
  @Test
  fun `draws a watermark inside its window and not outside`() {
    val step = stepFor(ImageOverlay(RED, Corner.BottomEnd, visibleDuring = WINDOW))
    val frame = background()

    withClue("the watermark is absent inside its window") {
      step.apply(frame, at(1.5.seconds)) shouldNotBeSameInstanceAs frame
    }
    withClue("the watermark is still drawn after its window") {
      step.apply(frame, at(3.seconds)) shouldBeSameInstanceAs frame
    }
    withClue("the watermark is drawn before its window") {
      step.apply(frame, at(0.5.seconds)) shouldBeSameInstanceAs frame
    }
  }

  @Test
  fun `draws text inside its window and not outside`() {
    val step = stepFor(TextOverlay("caption", TextStyle(), visibleDuring = WINDOW))
    val frame = background()

    withClue("the text is absent inside its window") {
      step.apply(frame, at(1.5.seconds)) shouldNotBeSameInstanceAs frame
    }
    withClue("the text is still drawn after its window") {
      step.apply(frame, at(3.seconds)) shouldBeSameInstanceAs frame
    }
  }

  @Test
  fun `includes the window's start and excludes its end`() {
    val step = stepFor(ImageOverlay(RED, Corner.TopStart, visibleDuring = WINDOW))
    val frame = background()

    withClue("the start of the window is excluded") { step.apply(frame, at(1.seconds)) shouldNotBeSameInstanceAs frame }
    withClue("the end of the window is included") { step.apply(frame, at(2.seconds)) shouldBeSameInstanceAs frame }
  }

  @Test
  fun `draws an untimed overlay on every frame`() {
    val step = stepFor(ImageOverlay(RED, Corner.BottomEnd))
    val frame = background()

    listOf(Duration.ZERO, 1.5.seconds, 99.seconds).forEach { time ->
      withClue("an untimed overlay was absent at $time") { step.apply(frame, at(time)) shouldNotBeSameInstanceAs frame }
    }
  }

  @Test
  fun `draws an authored opacity as the coverage it asks for`() {
    val context = renderingContext()
    val overlay = ImageOverlay(RED, Corner.TopStart, opacity = HALF)
    val plain = pixels(background(), context)
    val whole = movedBy(stepFor(ImageOverlay(RED, Corner.TopStart)), BASELINE, context, plain)
    withClue("the opaque watermark only moved the frame by $whole, so nothing here measures an alpha") {
      (whole > FLOOR) shouldBe true
    }

    val opacity = withClue("the watermark was not drawn") { overlay.frameAt(BASELINE, SPAN).shouldNotBeNull() }.opacity
    val moved = movedBy(stepFor(overlay), BASELINE, context, plain)

    withClue("a half alpha watermark moved $moved of a full $whole") {
      moved shouldBe (opacity * whole plusOrMinus whole * DRIFT)
    }
  }

  @Test
  fun `fades a watermark in across the middle of its ramp`() {
    val context = renderingContext()
    val overlay = ImageOverlay(RED, Corner.TopStart, animation = fade(inDuration = RAMP))
    val faded = stepFor(overlay)
    val plain = pixels(background(), context)
    val whole = movedBy(stepFor(ImageOverlay(RED, Corner.TopStart)), BASELINE, context, plain)
    withClue("the unfaded watermark only moved the frame by $whole, so nothing here measures a fade") {
      (whole > FLOOR) shouldBe true
    }

    val drawn =
      RAMP_POINTS.map { time ->
        val opacity =
          withClue("the watermark was not drawn at $time") {
            overlay.frameAt(time, SPAN).shouldNotBeNull()
          }.opacity
        val moved = movedBy(faded, time, context, plain)
        withClue("a fade at $time moved $moved of a full $whole") {
          moved shouldBe (opacity * whole plusOrMinus whole * DRIFT)
        }
        moved
      }

    withClue("the two points of the ramp drew the same picture: $drawn") { (drawn[0] < drawn[1]) shouldBe true }
    withClue("three quarters of the ramp drew as much as the unfaded watermark") { (drawn[1] < whole) shouldBe true }
  }

  @Test
  fun `fades text in across the middle of its ramp`() {
    val context = renderingContext()
    val overlay = TextOverlay(CAPTION, PLATED, animation = fade(inDuration = RAMP))
    val faded = stepFor(overlay)
    val plain = pixels(background(), context)
    val whole = movedBy(stepFor(TextOverlay(CAPTION, PLATED)), BASELINE, context, plain)
    withClue("the unfaded text only moved the frame by $whole, so nothing here measures a fade") {
      (whole > FLOOR) shouldBe true
    }

    RAMP_POINTS.forEach { time ->
      val opacity =
        withClue("the text was not drawn at $time") {
          overlay.frameAt(time, SPAN).shouldNotBeNull()
        }.opacity
      val moved = movedBy(faded, time, context, plain)
      withClue("a fade at $time moved $moved of a full $whole") {
        moved shouldBe (opacity * whole plusOrMinus whole * DRIFT)
      }
    }
  }

  @Test
  fun `slides a watermark across the middle of its ramp`() {
    val context = renderingContext()
    val overlay = ImageOverlay(RED, Corner.TopStart, animation = slideIn(TRAVEL, RAMP))
    val step = stepFor(overlay)
    val still = ImageOverlay(RED, Corner.TopStart)
    val resting = leftEdgeOf(pixels(stepFor(still).apply(background(), at(BASELINE)), context))
    val restingLeft = still.placedOn(FRAME, RASTER).rectOn(FRAME).left * FRAME.width

    RAMP_POINTS.forEach { time ->
      val sampled = withClue("the watermark was not drawn at $time") { overlay.frameAt(time, SPAN).shouldNotBeNull() }
      val expected =
        overlay
          .placedOn(FRAME, RASTER)
          .animatedBy(sampled)
          .rectOn(FRAME)
          .left * FRAME.width
      val drawn = leftEdgeOf(pixels(step.apply(background(), at(time)), context))

      withClue("a slide at $time moved the watermark ${drawn - resting} pixels from where it was authored") {
        (drawn - resting).toFloat() shouldBe (expected - restingLeft plusOrMinus EDGE_DRIFT)
      }
    }
  }

  @Test
  fun `draws nothing outside the window an animation ramps over`() {
    val overlay = ImageOverlay(RED, Corner.TopStart, visibleDuring = WINDOW, animation = fade(inDuration = RAMP))
    val step = stepFor(overlay)
    val frame = background()

    withClue("an animated watermark was drawn before its window") {
      step.apply(frame, at(0.5.seconds)) shouldBeSameInstanceAs frame
    }
    withClue("an animated watermark was drawn after its window") {
      step.apply(frame, at(3.seconds)) shouldBeSameInstanceAs frame
    }
  }

  @Test
  fun `ramps from the window's own start`() {
    val context = renderingContext()
    val overlay = ImageOverlay(RED, Corner.TopStart, visibleDuring = WINDOW, animation = fade(inDuration = WINDOW_RAMP))
    val step = stepFor(overlay)
    val plain = pixels(background(), context)
    val whole = movedBy(stepFor(ImageOverlay(RED, Corner.TopStart)), BASELINE, context, plain)
    withClue("the unfaded watermark only moved the frame by $whole, so nothing here measures a fade") {
      (whole > FLOOR) shouldBe true
    }
    val time = WINDOW.start + INTO_WINDOW

    val opacity =
      withClue("the watermark was not drawn at $time") {
        overlay.frameAt(time, SPAN).shouldNotBeNull()
      }.opacity
    val moved = movedBy(step, time, context, plain)

    withClue("a fade at $time moved $moved of a full $whole") {
      moved shouldBe (opacity * whole plusOrMinus whole * DRIFT)
    }
  }

  private fun background(): CIImage = CIImage(color = CIColor.blackColor).imageByCroppingToRect(FRAME_RECT)

  private fun movedBy(
    step: CoreImageEffect,
    time: Duration,
    context: CIContext,
    plain: FloatArray,
  ): Float {
    val drawn = pixels(step.apply(background(), at(time)), context)
    var total = 0f
    for (index in drawn.indices) total += abs(drawn[index] - plain[index])
    return total
  }

  private fun leftEdgeOf(pixels: FloatArray): Int {
    for (column in 0 until FRAME.width) {
      for (row in 0 until FRAME.height) {
        val offset = (row * FRAME.width + column) * CHANNELS
        if (pixels[offset] > RED_FLOOR && pixels[offset + 1] < GREEN_CEILING) return column
      }
    }
    return -1
  }

  private companion object {
    val WINDOW = TimeRange(1.seconds, 2.seconds)

    val RAMP = 2.seconds
    val QUARTER = 500.milliseconds
    val THREE_QUARTERS = 1_500.milliseconds
    val RAMP_POINTS = listOf(QUARTER, THREE_QUARTERS)

    val WINDOW_RAMP = 1.seconds
    val INTO_WINDOW = 250.milliseconds

    val TRAVEL = OverlayOffset(0.5f, 0f)

    const val CAPTION = "caption"

    val PLATED = TextStyle(backgroundColor = ArgbColor(0xFF6699CC))

    const val HALF = 0.5f
    const val DRIFT = 0.02f
    const val EDGE_DRIFT = 2f
    const val FLOOR = 100f
    const val RED_FLOOR = 0.5f
    const val GREEN_CEILING = 0.25f

    val RED =
      ImageSource.ofBytes(
        (
          "89504e470d0a1a0a0000000d4948445200000004000000020806000000" +
            "7fa87d630000001249444154789c63f8cfc0f01f1933a00b00000f210ff1" +
            "0437c69f0000000049454e44ae426082"
        ).decodeHex(),
      )
  }
}
