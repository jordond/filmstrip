package dev.jordond.filmstrip.effects.overlay

import android.graphics.Bitmap
import dev.jordond.filmstrip.color.ArgbColor
import dev.jordond.filmstrip.edit.TimeRange
import dev.jordond.filmstrip.geometry.Anchor
import dev.jordond.filmstrip.geometry.Corner
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.ImageSource
import dev.jordond.filmstrip.style.TextStyle
import io.kotest.assertions.withClue
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import io.kotest.matchers.types.shouldBeSameInstanceAs
import kotlin.math.abs
import kotlin.test.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

class RasterOverlayTest {
  @Test
  fun aStillOverlayAnswersTheSameSettingsForEveryFrame() {
    val overlay = overlayFor(watermark())

    overlay.getOverlaySettings(ONE_SECOND_US) shouldBeSameInstanceAs overlay.getOverlaySettings(0)
  }

  @Test
  fun anAnimatedOverlayReusesOneSettingsObject() {
    val overlay = overlayFor(watermark(animation = fade(inDuration = RAMP)))

    overlay.getOverlaySettings(ONE_SECOND_US) shouldBeSameInstanceAs overlay.getOverlaySettings(0)
  }

  @Test
  fun bothAsksForOneFrameSampleTheAnimationOnce() {
    var sampled = 0
    val overlay =
      overlayFor(
        watermark(
          animation =
            OverlayAnimation {
              sampled++
              OverlayFrame(opacity = 0.5f)
            },
        ),
      )

    overlay.getOverlaySettings(ONE_SECOND_US)
    overlay.getOverlaySettings(ONE_SECOND_US)
    sampled shouldBe 1

    overlay.getOverlaySettings(ONE_SECOND_US + 1)
    sampled shouldBe 2
  }

  @Test
  fun anAuthoredOpacityReachesTheAlphaScaleOnItsOwn() {
    val spec = watermark(opacity = 0.5f)
    val overlay = overlayFor(spec)

    val alpha = overlay.getOverlaySettings(ONE_SECOND_US).alphaScale

    alpha shouldBe spec.frameAt(1.seconds, SPAN)?.opacity
  }

  @Test
  fun aFadeReachesTheAlphaScaleTheSamplerAnswers() {
    val spec = watermark(animation = fade(inDuration = RAMP))
    val overlay = overlayFor(spec)

    listOf(500.milliseconds, 1_500.milliseconds).forEach { at ->
      val expected = spec.frameAt(at, SPAN) ?: error("the watermark is not drawn at $at")

      withClue("at $at") { overlay.getOverlaySettings(at.inWholeMicroseconds).alphaScale shouldBe expected.opacity }
    }
  }

  @Test
  fun aFrameOutsideTheWindowIsHandedNoAlpha() {
    val overlay = overlayFor(watermark(visibleDuring = TimeRange.of(Duration.ZERO, 1.seconds)))

    overlay.getOverlaySettings(TWO_SECONDS_US).alphaScale shouldBe 0f
  }

  @Test
  fun anAnchorCarriedOffTheFrameIsHeldAtMedia3sLimit() {
    val spec = watermark(animation = slideIn(OverlayOffset(1.5f, 1.5f), RAMP))
    val overlay = overlayFor(spec, frameAnchor = Anchor.BottomEnd)

    val anchor = overlay.getOverlaySettings(0).backgroundFrameAnchor

    anchor.first shouldBe 1f
    anchor.second shouldBe -1f
  }

  @Test
  fun aScaleReachesTheMultiplierOnTheRaster() {
    val spec = watermark(animation = OverlayAnimation { OverlayFrame(scale = 1.5f) })
    val overlay = overlayFor(spec)

    val scale = overlay.getOverlaySettings(0).scale

    val drawn = PLACEMENT.animatedBy(spec.frameAt(Duration.ZERO, SPAN)!!).size
    withClue("width: $scale") { (abs(scale.first - drawn.width.toFloat() / RASTER.width) < TOLERANCE) shouldBe true }
    withClue("height: $scale") {
      (abs(scale.second - drawn.height.toFloat() / RASTER.height) < TOLERANCE) shouldBe true
    }
  }

  @Test
  fun aPlateWidensTheRasterByItsPaddingOnEverySide() {
    val plated = TextStyle(fontSize = FONT_SIZE, backgroundColor = PLATE, maxWidth = MAX_WIDTH)
    val unplated = TextStyle(fontSize = FONT_SIZE, maxWidth = MAX_WIDTH)

    val withPlate = drawnText(WORD, plated, FRAME)
    val without = drawnText(WORD, unplated, FRAME)

    val padding = plated.platePaddingOn(FRAME)
    withPlate.width shouldBe without.width + 2 * padding
    withPlate.height shouldBe without.height + 2 * padding
  }

  @Test
  fun textWiderThanTheWrapWidthBreaksOntoASecondLine() {
    val once = drawnText(WORD, TextStyle(fontSize = FONT_SIZE, maxWidth = 1f), FRAME)

    val style = TextStyle(fontSize = FONT_SIZE, maxWidth = 1.5f * once.width / FRAME.width)
    val wrap = style.wrapWidthOn(FRAME)
    withClue("wrap $wrap against a word ${once.width} wide") {
      (once.width <= wrap && wrap < 2 * once.width) shouldBe true
    }

    val twice = drawnText("$WORD $WORD", style, FRAME)

    twice.height shouldBe 2 * once.height
    withClue("a ${twice.width} wide raster outgrew its $wrap wrap") { (twice.width <= wrap) shouldBe true }
  }

  private fun drawnText(
    text: String,
    style: TextStyle,
    frame: Size,
  ): Size = rasterizeText(text, style, frame, ANY_SIDE).shouldBeInstanceOf<TextRaster.Drawn<TextSamples>>().pixels.size

  private fun overlayFor(
    spec: OverlayEffect,
    frameAnchor: Anchor = Anchor.Center,
  ): RasterOverlay =
    RasterOverlay(
      bitmap = Bitmap.createBitmap(RASTER.width, RASTER.height, Bitmap.Config.ARGB_8888),
      spec = spec,
      placement = OverlayPlacement(PLACEMENT.size, PLACEMENT.overlayAnchor, frameAnchor),
      raster = RASTER,
      drawnRange = spec.drawnRangeWithin(SPAN),
    )

  private fun watermark(
    opacity: Float = 1f,
    visibleDuring: TimeRange? = null,
    animation: OverlayAnimation? = null,
  ) = ImageOverlay(SOURCE, Corner.BottomEnd, 0f, 0.2f, opacity, visibleDuring, animation)

  private companion object {
    val SOURCE = ImageSource.ofPath("/no/test/here/reads/it.png")
    val RASTER = Size(64, 64)
    val PLACEMENT = OverlayPlacement(Size(32, 32), Anchor.Center, Anchor.Center)
    val RAMP = 2.seconds
    val SPAN = TimeRange.of(Duration.ZERO, RAMP)

    const val ONE_SECOND_US = 1_000_000L
    const val TWO_SECONDS_US = 2_000_000L
    const val TOLERANCE = 1e-4f

    val FRAME = Size(1920, 1080)
    const val WORD = "Filmstrip"
    const val FONT_SIZE = 0.06f
    const val MAX_WIDTH = 0.55f
    val PLATE = ArgbColor(0x80000000)

    const val ANY_SIDE = Int.MAX_VALUE
  }
}
