package dev.jordond.filmstrip.ffmpeg

import dev.jordond.filmstrip.edit.outputLengthOf
import dev.jordond.filmstrip.edit.outputSlotOf
import dev.jordond.filmstrip.edit.outputSlotTime
import dev.jordond.filmstrip.effect.WINDOW_CLOCK
import dev.jordond.filmstrip.ffmpeg.internal.lowering.formatSeconds
import dev.jordond.filmstrip.ffmpeg.internal.lowering.resolvedGraph
import dev.jordond.filmstrip.geometry.Fill
import dev.jordond.filmstrip.internal.period
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.transform.internal.NEAREST_FRAME_TIE
import dev.jordond.filmstrip.transform.internal.nearestSourceFrame
import dev.jordond.filmstrip.transform.internal.sourceTimeOfSlot
import io.kotest.matchers.collections.shouldNotContain
import io.kotest.matchers.ints.shouldBeLessThan
import io.kotest.matchers.longs.shouldBeLessThan
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import kotlin.math.roundToLong
import kotlin.test.Test
import kotlin.time.Duration.Companion.microseconds
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.DurationUnit

/**
 * How a clip's clock lowers: speed, trims and spans that open off a frame, and sources at another
 * rate.
 */
class GraphRetimeLoweringTest : GraphLoweringCase() {
  // The retime sits ahead of every effect, so an effect reading the time reads the composition's, and the source window
  // stays what the trim wrote.
  @Test
  fun `a clip at speed retimes ahead of its effects and cuts to the slots of its output length`() {
    listOf(0.7, 1.5).forEach { speed ->
      val invocation = invocationFor(Fill.Black, clipEffects = listOf(compositionEffect()), speed = speed)
      val slots = outputSlotOf(outputLengthOf(2.seconds, speed), FrameRate.of(30))
      val graph = invocation.filterGraph

      graph shouldContain "trim=start=${formatSeconds(0.0)}:end=${formatSeconds(2.0 + 1.0 / 30)}," +
        "settb=expr=1/30000,setpts=expr=trunc((PTS-${formatSeconds(0.0)}/TB+$tie/TB)/$speed)+(${shiftAt(speed)})-" +
        "round($WINDOW_CLOCK/TB),fps=fps=30:start_time=0"
      graph.indexOf("start_time=0") shouldBeLessThan graph.indexOf("eq=")
      graph shouldContain "trim=end_frame=$slots,"
      invocation.seekSpeed shouldBe speed
    }
  }

  // Half a slot less half a source frame at the clip's speed, in the ticks a slot divides into. The slow end's frame
  // outlasts many slots, so its clock runs behind and the clones make up what that takes off the clip's end.
  @Test
  fun `a clip at speed moves its clock so a slot keeps the nearest frame`() {
    invocationFor(Fill.Black, speed = 1.5).filterGraph shouldContain "+(${shiftAt(1.5)})-"
    shiftAt(32.0) shouldBe 484L
    shiftAt(1.0 / 32) shouldBe -15_500L

    val slow = invocationFor(Fill.Black, speed = 1.0 / 32).filterGraph
    slow shouldContain "fps=fps=30:start_time=0,tpad=stop_mode=clone:stop=16,"
    invocationFor(Fill.Black, speed = 32.0).filterGraph shouldNotContain "start_time=0,tpad"
  }

  // Both ends of a trim that sits between two frames, so a slot can read the frame either side of it, with the clock
  // still counted from where the trim opens.
  @Test
  fun `a trim holding no frame reads past it through the retimed clock at speed one`() {
    val graph = invocationFor(Fill.Black, clipStart = 10.milliseconds, clipEnd = 30.milliseconds)

    graph.filterGraph shouldContain "trim=start=${formatSeconds(0.0)}:end=${formatSeconds(0.03 + 1.0 / 30)}," +
      "settb=expr=1/30000,setpts=expr=trunc((PTS-${formatSeconds(0.01)}/TB+$tie/TB)/1.0)+(0)-round($WINDOW_CLOCK/TB)"
    graph.seekKeepsEarlierFrames shouldBe true
  }

  @Test
  fun `a trim opening on a frame keeps the restarted clock at speed one`() {
    val frame = 1.seconds / 30
    val invocation = invocationFor(Fill.Black, clipStart = frame, clipEnd = frame + 10.milliseconds)

    invocation.filterGraph shouldNotContain "settb"
    invocation.seekKeepsEarlierFrames shouldBe false
  }

  // A quarter of a frame in, or the first microsecond past half a frame, the first slot shows the frame before the
  // trim, which a restarted clock skips. Three quarters in it shows the frame after, the one a restart opens on.
  @Test
  fun `a trim opening nearer the frame before it retimes at speed one`() {
    val frame = 1.seconds / 30
    listOf(frame / 4, (frame / 2).inWholeMicroseconds.microseconds + 1.microseconds).forEach { into ->
      invocationFor(Fill.Black, clipStart = frame + into, clipEnd = frame * 3).filterGraph shouldContain "settb"
    }
    invocationFor(Fill.Black, clipStart = frame + frame * 3 / 4, clipEnd = frame * 3).filterGraph shouldNotContain
      "settb"
  }

  // The span opens a quarter of a slot past slot 14's time, so the clock runs that quarter ahead of the slot it opens
  // on. Slot 14 reads the trim's start, whose nearest frame is 11, so the read opens half a frame ahead of that frame
  // and frame 10 never reaches the clock.
  @Test
  fun `a span opening past its first slot moves the clock by how far past it opens`() {
    val frame = 1.seconds / 30
    val opens = 475.milliseconds
    val invocation =
      invocationFor(Fill.Black, trackStart = opens, clipStart = frame * 10.6, clipEnd = frame * 10.6 + 500.milliseconds)
    val lead =
      (opens - outputSlotTime(outputSlotOf(opens, FrameRate.of(30)), FrameRate.of(30))).inWholeMicroseconds * 30 / 1_000
    val target =
      sourceTimeOfSlot(
        frame * 10.6,
        opens,
        1.0,
        outputSlotOf(opens, FrameRate.of(30)),
        FrameRate.of(30),
        frame * 10.6,
      )
    val shown = checkNotNull(nearestSourceFrame((0..40).map { frame * it }, target))
    val read = (frame * shown).inWholeMicroseconds.microseconds - frame / 2

    shown shouldBe 11
    invocation.filterGraph shouldContain "trim=start=${formatSeconds(read.toDouble(DurationUnit.SECONDS))}:"
    invocation.filterGraph shouldContain "/1.0)+($lead)-"
  }

  // The span opens a fifth of a slot ahead of slot 14's time, which takes more off the clock than the nearest frame's
  // move at 1.5 adds, so the clock runs behind its slots and the frames that costs the clip's end are held there.
  @Test
  fun `a span opening ahead of its first slot moves the clock back by how far ahead it opens`() {
    val frame = 1.seconds / 30
    val opens = 460.milliseconds
    val start = frame * 10.4
    val graph =
      invocationFor(Fill.Black, trackStart = opens, speed = 1.5, clipStart = start, clipEnd = start + 1.seconds)
        .filterGraph
    val lead =
      (
        (opens - outputSlotTime(outputSlotOf(opens, FrameRate.of(30)), FrameRate.of(30))).inWholeMicroseconds *
          30 /
          1_000.0
      ).roundToLong()
    val shift = shiftAt(1.5) + lead

    shift shouldBeLessThan 0L
    graph shouldContain "/1.5)+($shift)-"
    graph shouldContain "fps=fps=30:start_time=0,tpad=stop_mode=clone:stop=${-shift / 1_000 + 1},"
  }

  // fps alone keeps the frame its own rounding puts on a slot, which from 24 fps is the one before the nearest on one
  // slot in five, so the clock moves by half a slot less half that source's frame, in the thousand ticks to a slot.
  @Test
  fun `a source at another rate retimes at speed one`() {
    val graph = invocationFor(Fill.Black, sourceRate = FrameRate.of(24))

    graph.filterGraph shouldContain
      "settb=expr=1/30000,setpts=expr=trunc((PTS-${formatSeconds(0.0)}/TB+$tie/TB)/1.0)+(-125)-"
    graph.seekKeepsEarlierFrames shouldBe true
  }

  // ffmpeg's limit: 24000/1001 puts three frames in four off the clock's tick, and the lowering reads the source as
  // frames at that rate from zero. The read opens on the frame that grid puts nearest the first slot's source time,
  // frame 1 for a trim six tenths of a frame in, and the clock moves by that rate.
  @Test
  fun `a source rate off the clock's tick reads the grid it names`() {
    val rate = FrameRate.ntsc(24)
    val frame = rate.period
    val graph = invocationFor(Fill.Black, sourceRate = rate, clipStart = frame * 0.6, clipEnd = frame * 30).filterGraph
    val read = frame.inWholeMicroseconds.microseconds - frame / 2

    graph shouldContain "trim=start=${formatSeconds(read.toDouble(DurationUnit.SECONDS))}:"
    graph shouldContain "/1.0)+(-126)-"
  }

  // fps leaves a frame on its own slot's time base, and a live input meets it on whole microseconds.
  @Test
  fun `a retimed frame moves onto a whole microsecond`() {
    invocationFor(Fill.Black, speed = 1.5).filterGraph shouldContain "fps=fps=30:start_time=0,settb=expr=1/1000000"
  }

  @Test
  fun `a clip at speed one is not retimed`() {
    val graph = invocationFor(Fill.Black).filterGraph
    graph shouldNotContain "settb"
    graph shouldNotContain "start_time"
    graph shouldNotContain WINDOW_CLOCK
  }

  // The window's shift is written as a whole number of ticks, so what the seek landed on moves no frame's slot.
  @Test
  fun `a window at speed shifts the retime by the composition time it opens at`() {
    val graph = invocationFor(Fill.Black, speed = 0.7).resolvedGraph(emptyList(), 2.seconds)

    graph shouldContain "-round(${formatSeconds(2.0)}/TB)"
    graph shouldNotContain WINDOW_CLOCK
  }

  // How late the retimed clock reads every frame, the shared tie in the seconds the graph writes.
  private val tie = formatSeconds(NEAREST_FRAME_TIE.toDouble(DurationUnit.SECONDS))

  // The clock's shift for a 30 fps source on a 30 fps grid, read off the graph that writes it.
  private fun shiftAt(speed: Double): Long =
    invocationFor(Fill.Black, speed = speed)
      .filterGraph
      .substringAfter("/$speed)+(")
      .substringBefore(")")
      .toLong()
}
