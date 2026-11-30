package dev.jordond.filmstrip.ffmpeg

import dev.jordond.filmstrip.edit.TimeRange
import dev.jordond.filmstrip.effect.EffectResolution
import dev.jordond.filmstrip.effects.overlay.ImageOverlay
import dev.jordond.filmstrip.effects.overlay.fade
import dev.jordond.filmstrip.effects.overlay.placedOn
import dev.jordond.filmstrip.effects.overlay.rectOn
import dev.jordond.filmstrip.ffmpeg.internal.lowering.render
import dev.jordond.filmstrip.geometry.Corner
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.ImageSource
import io.kotest.assertions.withClue
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldStartWith
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlin.math.roundToInt
import kotlin.test.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/**
 * Still overlays lowered onto the graph: where a picture is placed, and when its window opens and closes.
 */
class EffectOverlayLoweringTest : EffectLoweringCase() {
  @Test
  fun `places a watermark where the shared placement puts it`() {
    val spec = ImageOverlay(overlayImage(WIDE), Corner.BottomEnd, margin = 0.04f, scale = 0.2f, opacity = 0.8f)
    val frame = Size(640, 360)
    val resolution = resolver.resolve(spec, capabilities(), attributes(frame))

    resolution.shouldBeInstanceOf<EffectResolution.Resolved>()
    val fragment = resolution.effect.fragment
    val placed = spec.placedOn(frame, WIDE)
    val rect = placed.rectOn(frame)
    fragment.auxInputs
      .single()
      .chain
      .render() shouldBe
      "scale=w=${placed.size.width}:h=${placed.size.height},format=pix_fmts=rgba,colorchannelmixer=aa=0.8"
    val x = (rect.left * frame.width).roundToInt()
    val y = (rect.top * frame.height).roundToInt()
    fragment.merge!!.render() shouldBe "overlay=x=$x:y=$y:eof_action=pass"
  }

  // The merge reads the clip's clock, which a scrubbed preview opens at the seek. The overlay's own
  // branch is carried to that seek instead, so the window rides there and the merge carries no gate
  // of its own.
  @Test
  fun `gates the window on the overlay's branch rather than on the merge`() {
    val spec =
      ImageOverlay(
        image = overlayImage(SQUARE),
        corner = Corner.TopStart,
        visibleDuring = TimeRange.of(1.seconds, 2.seconds),
      )
    val wholeComposition = attributes(Size(640, 360), span = TimeRange.of(Duration.ZERO, 6.seconds))
    val fragment = fragmentOf(spec, wholeComposition)

    fragment.auxInputs
      .single()
      .chain
      .render() shouldStartWith "scale=w=128:h=128,format=pix_fmts=rgba,colorchannelmixer=aa=0:enable=not(gte(t"
    gatedFrames(fragment) shouldBe branchFrames(1.seconds, 2.seconds)
    fragment.merge!!.render() shouldBe "overlay=x=14:y=14:eof_action=pass"
  }

  // A clip's branch counts from the clip's own start, and so does the image branch beside it, so a
  // window over 3 to 4 seconds of a clip occupying 2 to 6 is that clip's own 1 to 2.
  @Test
  fun `counts a clip's window from the clip rather than the composition`() {
    val spec =
      ImageOverlay(
        image = overlayImage(SQUARE),
        corner = Corner.TopStart,
        visibleDuring = TimeRange.of(3.seconds, 4.seconds),
      )
    val onSecondClip = attributes(Size(640, 360), span = TimeRange.of(2.seconds, 6.seconds))

    gatedFrames(fragmentOf(spec, onSecondClip)) shouldBe branchFrames(1.seconds, 2.seconds)
  }

  // A composition effect's span opens at zero, so the window it lowers to is unchanged.
  @Test
  fun `leaves a composition window where it was written`() {
    val spec =
      ImageOverlay(
        image = overlayImage(SQUARE),
        corner = Corner.TopStart,
        visibleDuring = TimeRange.of(1.seconds, 2.seconds),
      )
    val wholeComposition = attributes(Size(640, 360), span = TimeRange.of(Duration.ZERO, 6.seconds))

    gatedFrames(fragmentOf(spec, wholeComposition)) shouldBe branchFrames(1.seconds, 2.seconds)
  }

  // The window is taken from the shared run rather than read off the spec, so a window reaching
  // past the span is cut where the branch ends rather than gating past it.
  @Test
  fun `clips a window that outlasts the span`() {
    val spec =
      ImageOverlay(
        image = overlayImage(SQUARE),
        corner = Corner.TopStart,
        visibleDuring = TimeRange.of(1.seconds, 9.seconds),
      )
    val wholeComposition = attributes(Size(640, 360), span = TimeRange.of(Duration.ZERO, 6.seconds))

    gatedFrames(fragmentOf(spec, wholeComposition)) shouldBe branchFrames(1.seconds, 6.seconds)
  }

  // A still is placed in pixels too, so it is measured the same way an animated one is.
  @Test
  fun `refuses a still overlay it cannot measure`() {
    val spec = ImageOverlay(ImageSource.of("/no/such/logo.png"), Corner.TopStart)

    val resolution = resolver.resolve(spec, capabilities(), attributes(Size(640, 360)))

    resolution.shouldBeInstanceOf<EffectResolution.Unsupported>()
    withClue(resolution.message) { resolution.message.contains("header") shouldBe true }
  }

  // An open-ended window used to skip the gate altogether, which drew the overlay from the branch's
  // first frame. The run closes it against the span, and that is what the gate carries.
  @Test
  fun `gates an open-ended window on the run`() {
    val spec =
      ImageOverlay(
        image = overlayImage(SQUARE),
        corner = Corner.TopStart,
        visibleDuring = TimeRange.from(1.seconds),
      )
    val wholeComposition = attributes(Size(640, 360), span = TimeRange.of(Duration.ZERO, 6.seconds))

    gatedFrames(fragmentOf(spec, wholeComposition)) shouldBe branchFrames(1.seconds, 6.seconds)
  }

  // A window outside the span draws nothing, and an animation over it has nothing to drive. It is
  // not a refusal: the same overlay without the animation lowers the same way.
  @Test
  fun `drives nothing when the window falls outside the span`() {
    val spec =
      ImageOverlay(
        image = overlayImage(SQUARE),
        corner = Corner.TopStart,
        visibleDuring = TimeRange.of(10.seconds, 12.seconds),
        animation = fade(inDuration = 1.seconds),
      )

    val fragment = fragmentOf(spec, attributes(Size(640, 360), span = TimeRange.of(Duration.ZERO, 6.seconds)))

    fragment.sidecars shouldBe emptyList()
    fragment.merge!!.name shouldBe "overlay"
    // The run collapses onto the span's end, which no frame of the branch reaches, so the gate is
    // shut across the whole of it.
    gatedFrames(fragment).isEmpty() shouldBe true
  }
}
