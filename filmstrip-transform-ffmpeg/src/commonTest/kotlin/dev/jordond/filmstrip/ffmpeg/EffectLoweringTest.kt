package dev.jordond.filmstrip.ffmpeg

import dev.jordond.filmstrip.effect.EffectIds
import dev.jordond.filmstrip.effect.EffectResolution
import dev.jordond.filmstrip.effect.RenderApi
import dev.jordond.filmstrip.effect.RenderFeature
import dev.jordond.filmstrip.effects.geometry.Crop
import dev.jordond.filmstrip.effects.geometry.CropRect
import dev.jordond.filmstrip.effects.geometry.Flip
import dev.jordond.filmstrip.effects.geometry.KenBurns
import dev.jordond.filmstrip.effects.geometry.Rotate
import dev.jordond.filmstrip.effects.geometry.Scale
import dev.jordond.filmstrip.effects.geometry.applyTo
import dev.jordond.filmstrip.effects.geometry.retainedRect
import dev.jordond.filmstrip.effects.geometry.turnedFrame
import dev.jordond.filmstrip.effects.overlay.TextOverlay
import dev.jordond.filmstrip.ffmpeg.internal.lowering.render
import dev.jordond.filmstrip.geometry.Anchor
import dev.jordond.filmstrip.geometry.AspectRatio
import dev.jordond.filmstrip.geometry.FlipAxis
import dev.jordond.filmstrip.geometry.NormalizedRect
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.ImageSource
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlin.math.PI
import kotlin.test.Test

// The platform object is data here, so the whole catalogue is assertable with no ffmpeg installed.
class EffectLoweringTest : EffectLoweringCase() {
  @Test
  fun `declines a backend it was not written for`() {
    val gl = capabilities(RenderApi.OpenGlEs)

    resolver.resolve(Rotate(90), gl, attributes()) shouldBe null
  }

  @Test
  fun `rotates counter-clockwise`() {
    chainOf(Rotate(90)) shouldBe "transpose=dir=cclock"
    chainOf(Rotate(270)) shouldBe "transpose=dir=clock"
    chainOf(Rotate(180)) shouldBe "hflip,vflip"
  }

  // rotate turns clockwise for a positive angle, so a counter-clockwise turn is handed negated, onto the frame the
  // shared rule sizes.
  @Test
  fun `turns any other angle onto the frame the planner sized`() {
    val spec = Rotate(30)
    val input = Size(1280, 720)
    val frame = spec.turnedFrame(input)

    chainOf(spec, attributes(input)) shouldBe "rotate=a=${-30 * PI / 180}:ow=${frame.width}:oh=${frame.height}:c=black"
  }

  @Test
  fun `flips on the named axis`() {
    chainOf(Flip(FlipAxis.Horizontal)) shouldBe "hflip"
    chainOf(Flip(FlipAxis.Vertical)) shouldBe "vflip"
  }

  // The pixels are multiplied out here rather than left as an iw/ih expression, so the planner and
  // the export cannot round differently and disagree about the output frame.
  @Test
  fun `crops in real pixels from the top left`() {
    val rect = NormalizedRect(left = 0f, top = 0.5f, right = 0.5f, bottom = 1f)

    chainOf(CropRect(rect), attributes(Size(1920, 1080))) shouldBe "crop=w=960:h=540:x=0:y=540:exact=1"
  }

  @Test
  fun `lowers an aspect crop through the same rectangle`() {
    chainOf(Crop(AspectRatio.Portrait), attributes(Size(1920, 1080))) shouldBe "crop=w=607:h=1080:x=656:y=0:exact=1"
  }

  // Every figure comes from the shared size, and the crop is exact so a 4:2:0 frame is not cut a row short of it.
  @Test
  fun `cuts an odd frame to the size the planner reports`() {
    val frame = Size(180, 320)
    val crop = Crop(AspectRatio(4, 3))
    val cut = crop.retainedRect(frame).applyTo(frame)

    cut shouldBe Size(180, 135)
    chainOf(crop, attributes(frame)) shouldBe "crop=w=${cut.width}:h=${cut.height}:x=0:y=92:exact=1"
  }

  // The size stage is the tail the backend pins to the resolved output frame, so the effect that
  // decides that frame emits nothing of its own.
  @Test
  fun `scale claims the spec and emits nothing`() {
    val resolution = resolver.resolve(Scale(720), capabilities(), attributes())

    resolution.shouldBeInstanceOf<EffectResolution.Resolved>()
    chainOf(Scale(720)) shouldBe ""
  }

  // Text is drawn to a picture here and merged the way an image overlay is, so no drawtext is needed.
  @Test
  fun `lowers text as a picture merged where its anchor puts it`() {
    val withText = capabilities(features = setOf(RenderFeature.TextRendering))
    val resolution = resolver.resolve(TextOverlay("hello", anchor = Anchor.TopStart), withText, attributes())

    resolution.shouldBeInstanceOf<EffectResolution.Resolved>()
    val fragment = resolution.effect.fragment
    fragment.auxInputs
      .single()
      .image
      .shouldBeInstanceOf<ImageSource.Bytes>()
    fragment.merge!!.render() shouldBe "overlay=x=0:y=0:eof_action=pass"
  }

  @Test
  fun `refuses text where the capabilities draw none`() {
    resolver
      .resolve(TextOverlay("hello"), capabilities(), attributes())
      .shouldBeInstanceOf<EffectResolution.Unsupported>()
  }

  // A crop is resolved to whole pixels once, so that the plan and the export cannot disagree about
  // the frame, and a pan moves the region on every frame. It is refused by name rather than lowered
  // to a crop that stands still, which is the way an effect this backend cannot draw becomes a
  // wrong render instead of a refusal.
  @Test
  fun `refuses a pan by name`() {
    val pan = KenBurns(NormalizedRect.Full, NormalizedRect(0.2f, 0.2f, 0.8f, 0.8f))

    val resolution = resolver.resolve(pan, capabilities(), attributes())

    resolution.shouldBeInstanceOf<EffectResolution.Unsupported>()
    resolution.specId shouldBe EffectIds.KEN_BURNS
  }
}
