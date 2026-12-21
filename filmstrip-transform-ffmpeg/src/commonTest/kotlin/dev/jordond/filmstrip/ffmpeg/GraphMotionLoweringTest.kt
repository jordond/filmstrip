package dev.jordond.filmstrip.ffmpeg

import dev.jordond.filmstrip.edit.TrackContent
import dev.jordond.filmstrip.effect.FULL_SHUTTER
import dev.jordond.filmstrip.ffmpeg.internal.lowering.DecodedFrame
import dev.jordond.filmstrip.ffmpeg.internal.lowering.InputSource
import dev.jordond.filmstrip.ffmpeg.internal.lowering.Invocation
import dev.jordond.filmstrip.ffmpeg.internal.lowering.MotionFeed
import dev.jordond.filmstrip.ffmpeg.internal.lowering.formatSeconds
import dev.jordond.filmstrip.ffmpeg.internal.lowering.motionCommand
import dev.jordond.filmstrip.ffmpeg.internal.lowering.pictureSlots
import dev.jordond.filmstrip.ffmpeg.internal.lowering.resolvedGraph
import dev.jordond.filmstrip.ffmpeg.internal.lowering.toneMapFragment
import dev.jordond.filmstrip.geometry.Fill
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.media.HdrTransfer
import dev.jordond.filmstrip.transform.internal.SHUTTER_REACH
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedTrack
import dev.jordond.filmstrip.transform.internal.sourceTimeOfSlot
import dev.jordond.filmstrip.transform.internal.steadySpeedSteps
import io.kotest.matchers.collections.shouldContainInOrder
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.collections.shouldNotContain
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import kotlin.test.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.DurationUnit

class GraphMotionLoweringTest : GraphLoweringCase() {
  @Test
  fun `a clip with no shutter reads its file alone`() {
    val sharp = invocationFor(Fill.Black, clipEffects = listOf(compositionEffect()))
    val moving = invocationFor(Fill.Black, clipEffects = listOf(compositionEffect()), shutter = FULL_SHUTTER)

    sharp.inputs.map { it.source }.filterIsInstance<InputSource.Moving>() shouldHaveSize 0
    sharp.filterGraph shouldContain "[0:v]"
    sharp.filterGraph shouldNotContain "motion-opens"
    moving.filterGraph shouldContain "[1:v]trim=start=<motion-opens-1>[m1]"
    moving.filterGraph shouldNotContain "[0:v]"
    moving.filterGraph.replace("[1:v]trim=start=<motion-opens-1>[m1];", "").replace("[m1]", "[0:v]") shouldBe
      sharp.filterGraph
  }

  @Test
  fun `a feed is told the shutter and when each frame shows`() {
    listOf(0.5, 1.0, 1.5).forEach { speed ->
      val start = 300.milliseconds
      val feed =
        invocationFor(
          Fill.Black,
          clipStart = start,
          speed = speed,
          shutter = FULL_SHUTTER / 2,
        ).feed()
      val pass = feed.passes.single()

      feed.shutter shouldBe FULL_SHUTTER / 2
      pass.clipStart shouldBe start
      pass.shows.take(5) shouldBe
        List(5) { slot ->
          sourceTimeOfSlot(
            start,
            Duration.ZERO,
            steadySpeedSteps(speed, 2.seconds - start),
            slot.toLong(),
            FrameRate.of(30),
            start,
          )
        }
    }
  }

  @Test
  fun `a preview feed opens far enough ahead to find the first frame's motion`() {
    val invocation = invocationFor(Fill.Black, shutter = FULL_SHUTTER)
    val at = 1.seconds
    val command = invocation.commandOf(at)
    val graph = invocation.resolvedGraph(emptyList(), at)

    val opens = graph.substringAfter("[1:v]trim=start=").substringBefore("[m1]").toDouble()
    val reads = command[command.indexOf("-ss") + 1].toDouble()
    ((opens - reads) >= SHUTTER_REACH.toDouble(DurationUnit.SECONDS)) shouldBe true
    ((opens - reads) <= 0.2) shouldBe true
    command shouldContainInOrder listOf("-copyts", "-start_at_zero", "-ss", "-i", "/clip.mp4")
    invocation.commandOf(null) shouldNotContain "-ss"
    invocation.commandOf(null) shouldNotContain "-copyts"
    invocation.resolvedGraph(emptyList(), Duration.ZERO) shouldContain "[1:v]trim=start=${formatSeconds(0.0)}[m1]"
  }

  @Test
  fun `a feed writes its frames at their own times in one format`() {
    val command = invocationFor(Fill.Black, shutter = FULL_SHUTTER).commandOf(null)

    command shouldContainInOrder listOf("-fps_mode", "passthrough", "-enc_time_base", "filter", "-c:v", "rawvideo")
    command.takeLast(3) shouldBe listOf("-f", "nut", "pipe:1")
    command.single { "[0:v]" in it } shouldContain "format=pix_fmts=yuv444p16le[moving]"
  }

  @Test
  fun `a feed keeps the colour its source is tagged with`() {
    val decoded =
      DecodedFrame(
        pixelFormat = "yuvj422p",
        range = "pc",
        matrix = "smpte170m",
        primaries = "unknown",
        transfer = "bt709",
        chromaLocation = "center",
      )
    val invocation = invocationFor(Fill.Black, shutter = FULL_SHUTTER, decodes = mapOf(source to decoded))

    invocation.filterGraph shouldContain
      "[1:v]setparams=range=pc:color_trc=bt709:colorspace=smpte170m:chroma_location=center,trim=start="
    invocation.feed().format.name shouldBe "yuvj422p"
    invocation.feed().isFullRange shouldBe true
    invocation.feed().matrix shouldBe "smpte170m"
  }

  @Test
  fun `a tone mapped clip is mapped before its motion is measured`() {
    val sharp = invocationFor(Fill.Black, toneMaps = true)
    val moving = invocationFor(Fill.Black, toneMaps = true, shutter = FULL_SHUTTER)

    sharp.filterGraph shouldContain "lut1d="
    moving.filterGraph shouldNotContain "lut1d="
    moving.feed().graph() shouldContain "lut1d="
    moving.feed().sidecars.map { it.placeholder } shouldBe
      toneMapFragment(HdrTransfer.Pq).sidecars.map { it.placeholder }
    moving.feed().format.name shouldBe "yuv420p"
  }

  @Test
  fun `each clip has a feed of its own`() {
    val invocation = invocationFor(Fill.Black, passes = 3, shutter = FULL_SHUTTER)
    val feeds = invocation.inputs.mapNotNull { (it.source as? InputSource.Moving)?.feed }

    feeds.map { it.input } shouldBe listOf(0, 1, 2)
  }

  @Test
  fun `a feed reads no further back than its clip can show`() {
    val late = invocationFor(Fill.Black, clipStart = 1.seconds, shutter = FULL_SHUTTER)
    val opens =
      late
        .feed()
        .graph()
        .substringAfter("trim=start=")
        .substringBefore(":")
        .toDouble()

    (1.0 - opens >= SHUTTER_REACH.toDouble(DurationUnit.SECONDS)) shouldBe true
    (1.0 - opens <= 0.2) shouldBe true
    invocationFor(Fill.Black, shutter = FULL_SHUTTER).feed().graph() shouldNotContain "start="
    late.feed().graph(firstFrameOnly = true) shouldNotContain "trim"
    late.commandOf(1.seconds, firstFrameOnly = true) shouldContainInOrder listOf("-frames:v", "1", "pipe:1")
    late.commandOf(1.seconds, firstFrameOnly = true) shouldNotContain "-ss"
  }

  @Test
  fun `a looping clip's feed skips the pass that lays no picture`() {
    val length = 25.milliseconds
    val clips = List(5) { loopedClip(Duration.ZERO, length, length * it, sourceIndex = 0, shutter = FULL_SHUTTER) }
    val laid = clips.indices.filter { clips[it].pictureSlots(FrameRate.of(30)) > 0 }
    laid shouldBe listOf(0, 1, 3, 4)
    val track =
      ResolvedTrack(TrackContent.Video, looping = true, start = Duration.ZERO, clips = clips, layer = null)
    val read = loopedSourcesFor(loopingCompositionFor(listOf(track))).values.single().read

    val feed = loopingInvocationFor(track).feed()

    feed.passes.map { it.opens } shouldBe laid.map { read.passWindow(it)?.start }
    feed.passes.map { it.shows.size } shouldBe laid.map { 1 }
  }

  private fun Invocation.feed(): MotionFeed = inputs.firstNotNullOf { (it.source as? InputSource.Moving)?.feed }

  private fun Invocation.commandOf(
    at: Duration?,
    firstFrameOnly: Boolean = false,
  ): List<String> = motionCommand(feed(), "ffmpeg", "/clip.mp4", emptyList(), at, firstFrameOnly)
}
