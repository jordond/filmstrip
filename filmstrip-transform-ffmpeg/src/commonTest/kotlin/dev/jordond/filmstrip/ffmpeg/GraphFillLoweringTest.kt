package dev.jordond.filmstrip.ffmpeg

import dev.jordond.filmstrip.color.ArgbColor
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

class GraphFillLoweringTest : GraphLoweringCase() {
  @Test
  fun `a solid fill renders as a hex color on the pad`() {
    val graph = graphFor(fill = Fill.Solid(ArgbColor(0xFFFF0000)))

    graph shouldContain containedTail("0xff0000")
  }

  @Test
  fun `the same color reaches the gap a late-starting track leaves`() {
    val graph = graphFor(fill = Fill.Solid(ArgbColor(0xFFFF0000)), trackStart = 500.milliseconds)

    graph shouldContain "tpad=start=${outputSlotOf(500.milliseconds, FrameRate.of(30))}:color=0xff0000"
  }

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

  @Test
  fun `a dim of one half multiplies the background rather than offsetting it`() {
    val graph = graphFor(fill = Fill.Blurred(radius = 0.04f, dim = 0.5f))

    graph shouldContain "colorchannelmixer=rr=0.5:gg=0.5:bb=0.5"
    graph shouldNotContain "eq=brightness"
  }

  @Test
  fun `a crop fit never splits whatever the fill is`() {
    val graph = graphFor(fill = Fill.Blurred(), fit = Fit.Crop)

    graph shouldNotContain "split="
  }

  @Test
  fun `with no composition effect the bars are painted straight in`() {
    val graph = graphFor(fill = Fill.Solid(ArgbColor(0xFFFF0000)))

    graph shouldContain containedTail("0xff0000")
    graph shouldNotContain "yuva420p"
    graph shouldNotContain "overlay=shortest=1"
  }

  @Test
  fun `a composition effect defers a solid fill's bars to a final overlay`() {
    val graph = graphFor(fill = Fill.Solid(ArgbColor(0xFFFF0000)), compositionEffects = listOf(compositionEffect()))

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

  @Test
  fun `a kept grade defers a solid fill onto the codes the shared HDR light puts it at`() {
    val color = 0xFF308020.toInt()
    for (transfer in HdrTransfer.entries) {
      val graph = graphFor(fill = Fill.Solid(ArgbColor(color)), trackStart = 500.milliseconds, hdrTransfer = transfer)
      val (luma, cb, cr) = tenBitCodesFromSignal(transfer.signalFromNits(authoredHdrNits(ArgbColor(color))))

      graph shouldContain containedTail("black@0")
      graph shouldContain "tpad=start=${outputSlotOf(500.milliseconds, FrameRate.of(30))}:color=black@0"
      graph shouldContain "format=pix_fmts=yuv420p10le,lutyuv=y=$luma:u=$cb:v=$cr"
      graph shouldContain "overlay=shortest=1"
      graph shouldNotContain "0x308020"
    }
  }

  @Test
  fun `a kept grade writes the fill's codes once and loops that frame`() {
    val color = 0xFF308020.toInt()
    for (transfer in HdrTransfer.entries) {
      val graph = graphFor(fill = Fill.Solid(ArgbColor(color)), trackStart = 500.milliseconds, hdrTransfer = transfer)
      val (luma, cb, cr) = tenBitCodesFromSignal(transfer.signalFromNits(authoredHdrNits(ArgbColor(color))))
      val grade = "setparams=color_primaries=bt2020:color_trc=${transfer.ffmpegTag}:colorspace=bt2020nc"

      graph shouldContain
        "color=s=1920x1080:r=30,trim=end_frame=1,format=pix_fmts=yuv420p10le,lutyuv=y=$luma:u=$cb:v=$cr," +
        "$grade,loop=loop=-1:size=1[vbg]"
      graph.split("lutyuv").size shouldBe 2
    }
  }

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

  @Test
  fun `a deferred fill restamps joined clips onto the output frame grid ahead of the lead`() {
    for (transfer in HdrTransfer.entries) {
      val graph =
        graphFor(fill = Fill.Solid(ArgbColor(0)), trackStart = 500.milliseconds, hdrTransfer = transfer, passes = 2)

      graph shouldContain "[v0][v1]concat=n=2:v=1:a=0,copy,settb=expr=1/30[vcat];[vcat]tpad=start="
    }
  }

  @Test
  fun `a fill painted straight in restamps joined clips onto the output frame grid ahead of the lead`() {
    val graph = graphFor(fill = Fill.Solid(ArgbColor(0)), trackStart = 500.milliseconds, passes = 2)

    graph shouldContain "[v0][v1]concat=n=2:v=1:a=0,copy,settb=expr=1/30[vcat];[vcat]tpad=start="
    graph shouldNotContain "shortest=1"
  }

  @Test
  fun `a blurred fill still defers its gap's color when a composition effect runs`() {
    val graph =
      graphFor(fill = Fill.Blurred(), trackStart = 500.milliseconds, compositionEffects = listOf(compositionEffect()))

    graph shouldContain "tpad=start=${outputSlotOf(500.milliseconds, FrameRate.of(30))}:color=black@0"
    graph shouldContain "format=pix_fmts=yuva420p"
    graph shouldContain "color=c=0x000000:s=1920x1080:r=30"
    graph shouldContain "overlay=shortest=1"
  }

  @Test
  fun `flattens the fill between a color effect and a composition overlay`() {
    val graph =
      graphFor(
        fill = Fill.Solid(ArgbColor(0xFFFF0000)),
        compositionEffects = listOf(compositionEffect(), logoOverlay()),
      )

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

  @Test
  fun `a composition with only overlays paints the fill straight in`() {
    val graph =
      graphFor(
        fill = Fill.Solid(ArgbColor(0xFFFF0000)),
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

  private fun blurredAt(): Pair<Int, Int> = containedRect(Size(1920, 1080)).drawnAt(ChromaGrid.Subsampled)
}
