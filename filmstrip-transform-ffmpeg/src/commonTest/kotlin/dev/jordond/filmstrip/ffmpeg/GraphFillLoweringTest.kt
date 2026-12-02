package dev.jordond.filmstrip.ffmpeg

import dev.jordond.filmstrip.color.authoredHdrNits
import dev.jordond.filmstrip.color.signalFromNits
import dev.jordond.filmstrip.color.tenBitCodesFromSignal
import dev.jordond.filmstrip.edit.outputSlotOf
import dev.jordond.filmstrip.edit.outputSlotsOf
import dev.jordond.filmstrip.effects.spatial.SpatialBlurGraph
import dev.jordond.filmstrip.ffmpeg.internal.lowering.ChromaGrid
import dev.jordond.filmstrip.ffmpeg.internal.lowering.drawnAt
import dev.jordond.filmstrip.ffmpeg.internal.lowering.ffmpegTag
import dev.jordond.filmstrip.ffmpeg.internal.lowering.hdrPixelFormatFor
import dev.jordond.filmstrip.geometry.Fill
import dev.jordond.filmstrip.geometry.Fit
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.internal.periodText
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.media.HdrTransfer
import dev.jordond.filmstrip.transform.internal.geometry.backgroundGain
import dev.jordond.filmstrip.transform.internal.geometry.blurPlan
import io.kotest.assertions.withClue
import io.kotest.matchers.collections.shouldNotContain
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import kotlin.test.Test
import kotlin.time.Duration.Companion.microseconds
import kotlin.time.Duration.Companion.milliseconds

/**
 * How a fill lowers: the pad colour, the blurred background, the dim, and where the bars are painted
 * when a composition effect or a kept grade runs.
 */
class GraphFillLoweringTest : GraphLoweringCase() {
  @Test
  fun `a solid fill renders as a hex color on the pad`() {
    val graph = graphFor(fill = Fill.Solid(0xFFFF0000.toInt()))

    graph shouldContain containedTail("0xff0000")
  }

  @Test
  fun `the same color reaches the gap a late-starting track leaves`() {
    val graph = graphFor(fill = Fill.Solid(0xFFFF0000.toInt()), trackStart = 500.milliseconds)

    graph shouldContain "tpad=start=${outputSlotOf(500.milliseconds, FrameRate.of(30))}:color=0xff0000"
  }

  // A gap has no frame of its own to blur, so it falls back to black rather than reaching for a
  // frame that has not played yet.
  @Test
  fun `a blurred fill leaves the gap black`() {
    val graph = graphFor(fill = Fill.Blurred(), trackStart = 500.milliseconds)

    graph shouldContain "tpad=start=${outputSlotOf(500.milliseconds, FrameRate.of(30))}:color=0x000000"
  }

  @Test
  fun `a blurred fill splits into a cropped blurred background and a placed foreground`() {
    val output = Size(100, 200)
    val graph = graphFor(fill = Fill.Blurred(radius = 0.5f, dim = 0f), output = output)
    val rect = containedRect(output)

    graph shouldContain "split=2"
    graph shouldContain
      "scale=w=100:h=200:force_original_aspect_ratio=increase," +
      "crop=w=100:h=200:x=(in_w-out_w)/2:y=(in_h-out_h)/2:exact=1,scale="
    val (x, y) = rect.drawnAt(ChromaGrid.Subsampled)

    graph shouldContain "[v0fg]scale=w=${rect.width}:h=${rect.height}[v0sharp]"
    graph shouldContain "overlay=x=$x:y=$y"
  }

  // The report scenario: a 1920x1080 source into a 1080x1920 output, at a radius between the
  // ends of the range. Asserted against the fill's shared plan rather than a copied number.
  @Test
  fun `the cover blurs by the fill's shared plan`() {
    val fill = Fill.Blurred(radius = 0.04f)
    val output = Size(1080, 1920)
    val plan = fill.blurPlan(output)

    val graph = graphFor(fill = fill, output = output)

    graph shouldContain "scale=w=${plan.width}:h=${plan.heightOf(output.height)}:flags=area"
    graph shouldContain "convolution=0m=${SpatialBlurGraph.kernelMatrix(plan)}"
  }

  @Test
  fun `a zero dim emits no gain node`() {
    val graph = graphFor(fill = Fill.Blurred(radius = 0.04f, dim = 0f))

    graph shouldNotContain "colorchannelmixer"
  }

  @Test
  fun `a non-zero dim darkens only the background`() {
    val fill = Fill.Blurred(radius = 0.04f, dim = 0.3f)
    val gain = fill.backgroundGain

    val graph = graphFor(fill = fill)

    graph shouldContain "colorchannelmixer=rr=$gain:gg=$gain:bb=$gain"
    Regex("colorchannelmixer").findAll(graph).count() shouldBe 1
  }

  // eq's brightness is an additive offset, not a gain, so lowering a dim through it would zero a
  // mid-grey background instead of halving it. A gain multiplies, so 1 - 0.5 lands on a round,
  // unambiguous 0.5 rather than something only a formula could confirm.
  @Test
  fun `a dim of one half multiplies the background rather than offsetting it`() {
    val graph = graphFor(fill = Fill.Blurred(radius = 0.04f, dim = 0.5f))

    graph shouldContain "colorchannelmixer=rr=0.5:gg=0.5:bb=0.5"
    graph shouldNotContain "eq=brightness"
  }

  // Crop leaves no bars, so there is nothing for a blurred background to show through and the
  // tail stays the same single chain a solid fill uses.
  @Test
  fun `a crop fit never splits whatever the fill is`() {
    val graph = graphFor(fill = Fill.Blurred(), fit = Fit.Crop)

    graph shouldNotContain "split="
  }

  // With no composition effect to reach the fill, the graph paints the bars straight in.
  @Test
  fun `with no composition effect the bars are painted straight in`() {
    val graph = graphFor(fill = Fill.Solid(0xFFFF0000.toInt()))

    graph shouldContain containedTail("0xff0000")
    graph shouldNotContain "yuva420p"
    graph shouldNotContain "overlay=shortest=1"
  }

  // A composition effect can now reach the fill, so the color is withheld from every pad and
  // tpad, carried through as alpha, and only flattened onto the fill after the effect has run.
  @Test
  fun `a composition effect defers a solid fill's bars to a final overlay`() {
    val graph = graphFor(fill = Fill.Solid(0xFFFF0000.toInt()), compositionEffects = listOf(compositionEffect()))

    graph shouldContain containedTail("black@0")
    graph shouldContain "format=pix_fmts=yuva420p"
    graph shouldContain "color=c=0xff0000:s=1920x1080:r=30"
    graph shouldContain "overlay=shortest=1"

    val effectIndex = graph.indexOf("eq=brightness=0.1")
    val overlayIndex = graph.indexOf("overlay=shortest=1")
    withClue("the composition effect ran at $effectIndex, the overlay at $overlayIndex") {
      (effectIndex in 0 until overlayIndex) shouldBe true
    }
  }

  // A pad color is eight-bit sRGB drawn through the filter's own matrix, so on a kept grade the bars and the gap stay
  // empty and the flatten writes the codes the shared HDR light puts the color at, with no effect asking for it.
  @Test
  fun `a kept grade defers a solid fill onto the codes the shared HDR light puts it at`() {
    val color = 0xFF308020.toInt()
    for (transfer in HdrTransfer.entries) {
      val graph = graphFor(fill = Fill.Solid(color), trackStart = 500.milliseconds, hdrTransfer = transfer)
      val (luma, cb, cr) = tenBitCodesFromSignal(transfer.signalFromNits(authoredHdrNits(color)))

      graph shouldContain containedTail("black@0")
      graph shouldContain "tpad=start=${outputSlotOf(500.milliseconds, FrameRate.of(30))}:color=black@0"
      graph shouldContain "format=pix_fmts=yuv420p10le,lutyuv=y=$luma:u=$cb:v=$cr"
      graph shouldContain "overlay=shortest=1"
      graph shouldNotContain "0x308020"
    }
  }

  // The fill is flat, so its codes are written into one frame and that frame is looped, rather than converting and
  // re-reading a table on every frame the flatten pulls.
  @Test
  fun `a kept grade writes the fill's codes once and loops that frame`() {
    val color = 0xFF308020.toInt()
    for (transfer in HdrTransfer.entries) {
      val graph = graphFor(fill = Fill.Solid(color), trackStart = 500.milliseconds, hdrTransfer = transfer)
      val (luma, cb, cr) = tenBitCodesFromSignal(transfer.signalFromNits(authoredHdrNits(color)))
      val grade = "setparams=color_primaries=bt2020:color_trc=${transfer.ffmpegTag}:colorspace=bt2020nc"

      graph shouldContain
        "color=s=1920x1080:r=30,trim=end_frame=1,format=pix_fmts=yuv420p10le,lutyuv=y=$luma:u=$cb:v=$cr," +
        "$grade,loop=loop=-1:size=1[vbg]"
      graph.split("lutyuv").size shouldBe 2
    }
  }

  // A negotiation handed its grade can settle on no encoder, which reads the way one with no HDR profile does.
  @Test
  fun `a kept grade with no encoder named pins every clip's tail to yuv420p`() {
    for (transfer in HdrTransfer.entries) {
      val graph =
        invocationFor(
          fill = Fill.Black,
          hdrTransfer = transfer,
          encoderName = null,
          hdrPixelFormat = hdrPixelFormatFor(null, transfer),
        ).filterGraph

      graph shouldContain "format=pix_fmts=yuva420p[v0]"
      graph shouldContain "format=pix_fmts=yuv420p[vflat]"
    }
  }

  // concat writes microseconds, so a lead padded after it steps a rounded slot per frame. The deferred fill's flatten
  // stops on the picture's last frame, and one stamped early there loses the final slot.
  @Test
  fun `a deferred fill restamps joined clips onto the output frame grid ahead of the lead`() {
    for (transfer in HdrTransfer.entries) {
      val graph = graphFor(fill = Fill.Solid(0), trackStart = 500.milliseconds, hdrTransfer = transfer, passes = 2)

      graph shouldContain "[v0][v1]concat=n=2:v=1:a=0,copy,settb=expr=1/30[vcat];[vcat]tpad=start="
    }
  }

  // Nothing drops a slot when the fill is painted straight in, but the drift would still reach the written timestamps.
  @Test
  fun `a fill painted straight in restamps joined clips onto the output frame grid ahead of the lead`() {
    val graph = graphFor(fill = Fill.Solid(0), trackStart = 500.milliseconds, passes = 2)

    graph shouldContain "[v0][v1]concat=n=2:v=1:a=0,copy,settb=expr=1/30[vcat];[vcat]tpad=start="
    graph shouldNotContain "shortest=1"
  }

  // A gap has no frame to blur either way, so it defers the same color a solid fill would, even
  // though the blurred bars themselves never do.
  @Test
  fun `a blurred fill still defers its gap's color when a composition effect runs`() {
    val graph =
      graphFor(fill = Fill.Blurred(), trackStart = 500.milliseconds, compositionEffects = listOf(compositionEffect()))

    graph shouldContain "tpad=start=${outputSlotOf(500.milliseconds, FrameRate.of(30))}:color=black@0"
    graph shouldContain "format=pix_fmts=yuva420p"
    graph shouldContain "color=c=0x000000:s=1920x1080:r=30"
    graph shouldContain "overlay=shortest=1"
  }

  // The fill goes in after the color effect and before the overlay, so the overlay draws on an opaque frame with
  // the bars already painted.
  @Test
  fun `flattens the fill between a color effect and a composition overlay`() {
    val graph =
      graphFor(fill = Fill.Solid(0xFFFF0000.toInt()), compositionEffects = listOf(compositionEffect(), logoOverlay()))

    val effectIndex = graph.indexOf("eq=brightness=0.1")
    val fillIndex = graph.indexOf("color=c=0xff0000:s=1920x1080:r=30")
    val flattenIndex = graph.indexOf("overlay=shortest=1")
    val overlayIndex = graph.indexOf("overlay=x=0:y=0")
    withClue("the color effect ran at $effectIndex, the fill at $fillIndex") {
      (effectIndex in 0 until fillIndex) shouldBe true
    }
    withClue("the fill came at $fillIndex, the flatten at $flattenIndex") {
      (fillIndex in 0 until flattenIndex) shouldBe true
    }
    withClue("the flatten ran at $flattenIndex, the overlay at $overlayIndex") {
      (flattenIndex in 0 until overlayIndex) shouldBe true
    }
    graph shouldContain "[vflat][vfx1a0]overlay=x=0:y=0:format=yuv420:alpha=straight[vfx1]"
  }

  // Nothing ahead of an overlay can reach the fill, so the bars and the gap take its color straight away and the
  // overlay draws on an opaque frame.
  @Test
  fun `a composition with only overlays paints the fill straight in`() {
    val graph =
      graphFor(
        fill = Fill.Solid(0xFFFF0000.toInt()),
        trackStart = 500.milliseconds,
        compositionEffects = listOf(logoOverlay()),
      )

    graph shouldContain containedTail("0xff0000")
    graph shouldContain "tpad=start=${outputSlotOf(500.milliseconds, FrameRate.of(30))}:color=0xff0000"
    graph shouldContain "overlay=x=0:y=0"
    graph shouldNotContain "yuva420p"
    graph shouldNotContain "black@0"
    graph shouldNotContain "overlay=shortest=1"
  }

  // The blurred letterbox closes each clip on the merge of its two copies, and that merge takes the
  // same cut the plain tail does.
  @Test
  fun `closes a blurred tail on the slots its span covers`() {
    val laid = gridTrack(listOf(OFF_GRID_LENGTH))
    val slots = outputSlotsOf(laid.clips.single().span, FrameRate.of(GRID_RATE)).count()

    val graph = gridInvocationFor(laid, fill = Fill.Blurred()).filterGraph

    graph shouldContain
      "overlay=x=${blurredAt().first}:y=${blurredAt().second}:format=yuv420:alpha=straight,setsar=r=1," +
      "setpts=expr=PTS+eq(PTS\\,PREV_INPTS)*ceil(${FrameRate.of(GRID_RATE).periodText}/TB)," +
      "fps=fps=$GRID_RATE,tpad=stop_mode=clone:stop=2,trim=end_frame=$slots,"
  }

  // Where the sharp half of a NARROW clip's blurred tail is laid in a sixteen by nine frame.
  private fun blurredAt(): Pair<Int, Int> = containedRect(Size(1920, 1080)).drawnAt(ChromaGrid.Subsampled)
}
