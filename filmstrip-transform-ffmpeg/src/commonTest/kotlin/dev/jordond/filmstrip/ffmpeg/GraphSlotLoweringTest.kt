package dev.jordond.filmstrip.ffmpeg

import dev.jordond.filmstrip.edit.TrackContent
import dev.jordond.filmstrip.edit.outputSlotOf
import dev.jordond.filmstrip.edit.outputSlotsOf
import dev.jordond.filmstrip.ffmpeg.internal.lowering.InputSource
import dev.jordond.filmstrip.ffmpeg.internal.lowering.arguments
import dev.jordond.filmstrip.ffmpeg.internal.lowering.formatSeconds
import dev.jordond.filmstrip.transform.internal.passesCovering
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedTrack
import io.kotest.assertions.withClue
import io.kotest.matchers.collections.shouldNotContain
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import kotlin.test.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.time.DurationUnit

/**
 * How laid passes lower onto the output frame grid: looping tracks, the slots a span covers, and the
 * lead ahead of a late track.
 */
class GraphSlotLoweringTest : GraphLoweringCase() {
  // A looping track names the same clip once per pass, and one decoder per pass would mean opening
  // the same file five times for a run of two, each holding frames of its own.
  @Test
  fun `a looping track opens each of its clips once and splits the branch per pass`() {
    val laid = loopingTrack()
    val invocation = loopingInvocationFor(laid)

    invocation.inputs.count { it.source is InputSource.OfPath } shouldBe laid.clips.distinctBy { it.sourceIndex }.size
    laid.clips.distinctBy { it.sourceIndex }.forEachIndexed { input, clip ->
      val passes = laid.clips.count { it.sourceIndex == clip.sourceIndex }
      // Anchored on the pad, since "split=n" is a substring of "asplit=n" and either assertion
      // alone would then be carried by the other node.
      invocation.filterGraph shouldContain "[$input:v]split=$passes"
      invocation.filterGraph shouldContain "[$input:a:0]asplit=$passes"
    }
  }

  // -stream_loop carries each repeat at rising timestamps, which is what used to make an atrim
  // written for the clip's own window drop every pass after the first.
  @Test
  fun `a looping track asks ffmpeg for no stream loop`() {
    val laid = loopingTrack()
    val arguments =
      loopingInvocationFor(laid)
        .arguments(TOOLCHAIN, FfmpegConfig(), laid.clips.map { "/clips/source.mp4" }, emptyList(), "/out.mp4")

    arguments.shouldNotContain("-stream_loop")
  }

  // Every pass reads a branch of its own off the split and windows that, the cut last pass
  // included, so a pass stops where the plan said rather than where its source ends. Opening one
  // input per pass would window the input pads instead, which is what this pins against.
  @Test
  fun `every laid pass windows the branch it was split onto and the concat joins them all`() {
    val laid = loopingTrack()
    val graph = loopingInvocationFor(laid).filterGraph

    val passes = mutableMapOf<Int, Int>()
    laid.clips.forEach { clip ->
      // The track is the first, so its inputs open in the order its clips first appear, which for
      // this fixture is the source index itself.
      val pass = passes.getOrElse(clip.sourceIndex) { 0 }
      passes[clip.sourceIndex] = pass + 1
      val start = formatSeconds(clip.start.toDouble(DurationUnit.SECONDS))
      val end = formatSeconds(clip.end.toDouble(DurationUnit.SECONDS))
      graph shouldContain "[v${clip.sourceIndex}p$pass]trim=start=$start:end=$end"
      graph shouldContain "[a${clip.sourceIndex}p$pass]atrim=start=$start:end=$end"
    }
    graph shouldContain "]concat=n=${laid.clips.size}:v=1:a=0"
  }

  // A clip's frames are cut to the slots its span covers on the output grid, and its last frame is
  // cloned ahead of the cut so a span that runs past the source still has a frame for every slot.
  // A branch ending on its last frame's own time has that end moved a slot on ahead of fps.
  @Test
  fun `cuts a clip to the slots its span covers and holds its last frame into them`() {
    val laid = gridTrack(listOf(OFF_GRID_LENGTH))
    val slots = outputSlotsOf(laid.clips.single().span, GRID_RATE).count()

    val graph = gridInvocationFor(laid).filterGraph

    graph shouldContain
      "setsar=r=1,setpts=expr=PTS+eq(PTS\\,PREV_INPTS)*ceil(1/($GRID_RATE*TB)),fps=fps=$GRID_RATE," +
      "tpad=stop_mode=clone:stop=2,trim=end_frame=$slots,setpts=expr=PTS-STARTPTS,format=pix_fmts=yuv420p[v0]"
  }

  // Three clips of 1.010 s meet on either side of a half slot, so the middle one covers a slot more
  // than the two either side of it. Rounding each clip's own length instead gives all three the same
  // count and loses a slot by the end of the third.
  @Test
  fun `cuts back to back clips to the slots between their snapped boundaries`() {
    val laid = gridTrack(List(3) { OFF_GRID_LENGTH })
    val counts = laid.clips.map { outputSlotsOf(it.span, GRID_RATE).count() }
    withClue("every clip covers ${counts.first()} slots, so no seam moved") {
      (counts.distinct().size > 1) shouldBe true
    }

    val graph = gridInvocationFor(laid).filterGraph

    counts.forEachIndexed { index, slots ->
      graph shouldContain "trim=end_frame=$slots,setpts=expr=PTS-STARTPTS,format=pix_fmts=yuv420p[v$index]"
    }
    graph shouldContain "[v0][v1][v2]concat=n=3:v=1:a=0"
  }

  // A clip between two others that reaches no point half way between two slots covers none of them,
  // so it lays no picture at all. Its sound is exact rather than snapped, so the audio still joins it.
  @Test
  fun `lays no picture for a clip that covers no slot and keeps its sound`() {
    val laid = gridTrack(listOf(1.seconds, UNDER_HALF_SLOT, 1.seconds))
    withClue("the middle clip covers a slot") { outputSlotsOf(laid.clips[1].span, GRID_RATE).isEmpty() shouldBe true }

    val graph = gridInvocationFor(laid).filterGraph

    graph shouldContain "[v0][v2]concat=n=2:v=1:a=0"
    graph shouldNotContain "[1:v]"
    graph shouldContain "[a0c0][a0c1][a0c2]concat=n=3:v=0:a=1"
  }

  // A looping pass the run cuts to under half a slot lays no picture, so the split its passes read
  // their pictures from has one outlet fewer than the one they read their sound from. An outlet
  // nothing reads is a graph ffmpeg refuses to run.
  @Test
  fun `splits a looping clip's picture only onto the passes that lay one`() {
    val passes =
      passesCovering(listOf(1.seconds), 2.seconds + UNDER_HALF_SLOT).map { pass ->
        loopedClip(start = Duration.ZERO, length = pass.length, offset = pass.offset, sourceIndex = pass.index)
      }
    val laid = ResolvedTrack(TrackContent.AudioAndVideo, looping = true, start = Duration.ZERO, clips = passes)
    val pictured = passes.count { !outputSlotsOf(it.span, GRID_RATE).isEmpty() }
    withClue("$pictured of ${passes.size} passes lay a picture") { (pictured in 2..<passes.size) shouldBe true }

    val graph = gridInvocationFor(laid).filterGraph

    graph shouldContain "[0:v]split=$pictured["
    graph shouldContain "[0:a:0]asplit=${passes.size}["
    graph shouldContain "concat=n=$pictured:v=1:a=0"
  }

  // The gap ahead of a late track is the slots its start covers, the count the browser encodes and
  // Apple inserts, rather than a duration ffmpeg rounds for itself. Half a slot rounds up onto one.
  @Test
  fun `leads a late track with the slots its start covers`() {
    val graph = gridInvocationFor(gridTrack(listOf(1.seconds), start = HALF_SLOT_START)).filterGraph

    graph shouldContain "tpad=start=${outputSlotOf(HALF_SLOT_START, GRID_RATE)}:color=0x000000"
  }

  // A start short of half a slot rounds down onto the first slot, so there is no gap to lay.
  @Test
  fun `lays no lead for a start short of half a slot`() {
    outputSlotOf(SHORT_START, GRID_RATE) shouldBe 0L

    val graph = gridInvocationFor(gridTrack(listOf(1.seconds), start = SHORT_START)).filterGraph

    graph shouldNotContain "tpad=start"
  }
}
