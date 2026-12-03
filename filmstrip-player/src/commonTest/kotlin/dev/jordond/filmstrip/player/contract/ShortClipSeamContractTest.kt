package dev.jordond.filmstrip.player.contract

import dev.jordond.filmstrip.edit.CLIP_SPEED_RANGE
import dev.jordond.filmstrip.edit.Clip
import dev.jordond.filmstrip.edit.ClipSpeed
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.TimeRange
import dev.jordond.filmstrip.edit.Track
import dev.jordond.filmstrip.edit.outputSlotTime
import dev.jordond.filmstrip.edit.outputSlotsOf
import dev.jordond.filmstrip.edit.sourceLengthOf
import dev.jordond.filmstrip.media.FrameRate
import io.kotest.assertions.withClue
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.shouldBe
import kotlin.test.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds

abstract class ShortClipSeamContractTest(
  backend: ShortClipBackend,
) : ShortClipCellReader(backend) {
  @Test
  fun cellSeamOnASlot() = assertSeam(a = 0.milliseconds, b = 500.milliseconds, c = 1_000.milliseconds)

  @Test
  fun cellSeamBetweenTwoSlots() = assertSeam(a = 0.milliseconds, b = 475.milliseconds, c = 1_000.milliseconds)

  @Test
  fun cellFirstTrimOpeningBetweenTwoSourceFrames() =
    assertSeam(a = 110.milliseconds, b = 610.milliseconds, c = 1_100.milliseconds)

  @Test
  fun cellSeamBetweenTwoSlotsAfterAFirstTrimOpeningBetweenTwoSourceFrames() =
    assertSeam(a = 110.milliseconds, b = 585.milliseconds, c = 1_100.milliseconds)

  @Test
  fun cellSeamBetweenTwoSlotsAtHalfTheSpeed() =
    assertSeam(a = 110.milliseconds, b = 400.milliseconds, c = 700.milliseconds, speed = 0.5)

  @Test
  fun cellSeamBetweenTwoSlotsAtFourTimesTheSpeed() =
    assertSeam(a = 110.milliseconds, b = 700.milliseconds, c = 1_400.milliseconds, speed = 4.0)

  @Test
  fun cellSeamBetweenTwoSlotsOnASyncSampleAtTwiceTheSpeed() =
    assertSeam(
      a = 110.milliseconds,
      b = 1_000.milliseconds,
      c = 1_400.milliseconds,
      speed = 2.0,
      syncAt = 1_000.milliseconds,
    )

  @Test
  fun cellSeamBetweenTwoSlotsOnASyncSampleAtFourTimesTheSpeed() =
    assertSeam(
      a = 110.milliseconds,
      b = 1_000.milliseconds,
      c = 1_400.milliseconds,
      speed = 4.0,
      syncAt = 1_000.milliseconds,
    )

  @Test
  fun cellSeamBetweenTwoSlotsOnASourceFasterThanTheGrid() =
    assertCell(source = { sourceAt(FASTER_RATE) }, sourceRate = FASTER_RATE) { source ->
      val lead = Cut(TimeRange.of(Duration.ZERO, LEAD_IN), 1.0)
      val a = 105.milliseconds
      val b = 350.milliseconds
      val c = 700.milliseconds
      val run = runOf(lead, Cut(TimeRange.of(a, b), 1.0), Cut(TimeRange.of(b, c), 1.0))
      val seam = outputSlotsOf(run.last().span, frameRate).first
      val uncut = PlacedClip(Cut(TimeRange.of(a, c), 1.0), TimeRange.of(LEAD_IN, LEAD_IN + c - a))
      val reads =
        (seam - SLOTS_EACH_SIDE until seam + SLOTS_EACH_SIDE).map {
          readOf(
            uncut,
            it,
            sourceRate = FASTER_RATE,
          )
        }
      val first = reads.first { it.slot == seam - 1 }
      val second = reads.first { it.slot == seam }
      val edit =
        Composition(
          listOf(
            Track(
              listOf(
                Clip(movingSource(), lead.trim),
                Clip(source, TimeRange.of(a, b)),
                Clip(source, TimeRange.of(b, c)),
              ),
            ),
          ),
        )
      val plain =
        Composition(listOf(Track(listOf(Clip(movingSource(), lead.trim), Clip(source, TimeRange.of(a, c))))))
      Cell(edit, reads, seam = Seam(seam, plain, differs = first.sourceFrame != second.sourceFrame))
    }

  @Test
  fun cellARunHeadCoveringNoSlotHoldsTheSlotAfterItAtItsTrim() =
    assertCell { source ->
      val fast = CLIP_SPEED_RANGE.endInclusive
      val run =
        runOf(
          Cut(TimeRange.of(Duration.ZERO, 210.milliseconds), 1.0),
          Cut(TimeRange.of(400.milliseconds, 432.milliseconds), fast),
          Cut(TimeRange.of(432.milliseconds, 1_000.milliseconds), fast),
          Cut(TimeRange.of(1_000.milliseconds, 1_400.milliseconds), 1.0),
        )
      val covered = outputSlotsOf(run[2].span, frameRate).first
      withClue("the second clip covers no slot and the third the one before its predecessor's span") {
        outputSlotsOf(run[1].span, frameRate).isEmpty().shouldBeTrue()
        (outputSlotTime(covered, frameRate) < run[1].span.start).shouldBeTrue()
        run[2].runStart shouldBe 400.milliseconds
      }
      val reads = listOf(readOf(run[0], covered - 1), readOf(run[2], covered), readOf(run[3], covered + 1))
      Cell(editOf(source, run), reads)
    }

  @Test
  fun cellATrimGapBetweenTwoClipsHoldsTheSlotAtTheSecondTrim() =
    assertBoundary(
      Cut(TimeRange.of(110.milliseconds, 585.milliseconds), 1.0),
      Cut(TimeRange.of(600.milliseconds, 1_100.milliseconds), 1.0),
    )

  @Test
  fun cellASpeedChangeBetweenTwoClipsHoldsTheSlotAtTheSecondTrim() =
    assertBoundary(
      Cut(TimeRange.of(110.milliseconds, 585.milliseconds), 1.0),
      Cut(TimeRange.of(585.milliseconds, 1_100.milliseconds), 2.0),
    )

  private fun assertBoundary(
    first: Cut,
    second: Cut,
  ) = assertCell { source ->
    val run = runOf(first, second)
    val seam = outputSlotsOf(run[1].span, frameRate).first
    withClue("the second clip does not play on from the first") { run[1].runStart shouldBe second.trim.start }
    val reads = listOf(readOf(run[0], seam - 1), readOf(run[1], seam), readOf(run[1], seam + 1))
    Cell(editOf(source, run), reads)
  }

  private fun assertSeam(
    a: Duration,
    b: Duration,
    c: Duration,
    speed: Double = 1.0,
    syncAt: Duration? = null,
  ) = assertCell { source ->
    syncAt?.let { at ->
      syncSampleTimes(source)?.let { times -> if (at !in times) noSyncSampleAt(at, times) }
    }
    val run = runOf(Cut(TimeRange.of(a, b), speed), Cut(TimeRange.of(b, c), speed))
    val seam = seamSlotOf(run)
    val whole = checkNotNull(run.last().span.endExclusive)
    val uncut = PlacedClip(Cut(TimeRange.of(a, c), speed), TimeRange.of(Duration.ZERO, whole))
    val slots = (seam - SLOTS_EACH_SIDE until seam + SLOTS_EACH_SIDE).toList()
    withClue("the slot before the seam belongs to the first clip") {
      outputSlotsOf(run.first().span, frameRate).last shouldBe seam - 1
    }
    withClue("no read sits on a tie between two frames") {
      val ties = slots.filter { sitsOnATie(a + sourceLengthOf(outputSlotTime(it, frameRate), speed), frameRate) }
      ties.isEmpty().shouldBeTrue()
    }
    val read = if (speed == 1.0) slots else outputSlotsOf(uncut.span, frameRate).toList()
    val reads = read.map { slot -> readOf(uncut, slot) }
    val seamReads = reads.filter { it.slot == seam - 1 || it.slot == seam }
    val plain = Composition(listOf(Track(listOf(Clip(source, TimeRange.of(a, c), speed = ClipSpeed.Constant(speed))))))
    Cell(
      editOf(source, run),
      reads,
      seam = Seam(seam, plain, differs = seamReads.first().sourceFrame != seamReads.last().sourceFrame),
    )
  }

  private fun seamSlotOf(run: List<PlacedClip>): Long = outputSlotsOf(run.last().span, frameRate).first

  private companion object {
    const val SLOTS_EACH_SIDE = 3

    val FASTER_RATE: FrameRate = FrameRate.of(60)
    val LEAD_IN = 500.milliseconds
  }
}
