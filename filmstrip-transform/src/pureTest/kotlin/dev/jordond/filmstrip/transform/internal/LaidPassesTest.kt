package dev.jordond.filmstrip.transform.internal

import dev.jordond.filmstrip.edit.TimeRange
import dev.jordond.filmstrip.edit.clipOffsetsOf
import dev.jordond.filmstrip.edit.outputLengthOf
import dev.jordond.filmstrip.edit.outputSlotsOf
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.test.LoopingCases
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe
import kotlin.test.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

class LaidPassesTest {
  @Test
  fun `passes laid from output lengths at speed tile the output run`() {
    val lengths = listOf(outputLengthOf(1_400.milliseconds, 0.7), outputLengthOf(900.milliseconds, 1.5))

    val passes = passesCovering(lengths, 5.seconds)

    passes.map { it.index } shouldBe listOf(0, 1, 0, 1)
    passes.map { it.length } shouldBe listOf(2.seconds, 600.milliseconds, 2.seconds, 400.milliseconds)
    passes.last().offset shouldBe 4_600.milliseconds
  }

  @Test
  fun `a run lays a whole pass for every length that fits and cuts the last`() {
    val passes = passesCovering(listOf(1.seconds), 2_500.milliseconds)

    passes.size shouldBe 3
    passes.dropLast(1).forEach { it.length shouldBe 1.seconds }
    passes.last().length shouldBe 500.milliseconds
  }

  @Test
  fun `the passes fill exactly what they were given`() {
    passesCovering(listOf(1.seconds), 2_600.milliseconds)
      .fold(Duration.ZERO) { total, pass -> total + pass.length } shouldBe 2_600.milliseconds
  }

  @Test
  fun `each pass opens where the one before it ended`() {
    val passes = passesCovering(listOf(1_100.milliseconds, 900.milliseconds), 3.seconds)

    passes.first().offset shouldBe Duration.ZERO
    passes.zipWithNext().forEach { (left, right) -> right.offset shouldBe left.offset + left.length }
  }

  @Test
  fun `a run of clips repeats in order rather than one clip at a time`() {
    val passes = passesCovering(listOf(1.seconds, 1.seconds), 3.seconds)

    passes.map { it.index } shouldBe listOf(0, 1, 0)
  }

  @Test
  fun `a fill of the run's own length lays one uncut pass per clip`() {
    val lengths = listOf(1_100.milliseconds, 900.milliseconds, 700.milliseconds)

    val passes = passesCovering(lengths, lengths.fold(Duration.ZERO, Duration::plus))

    passes.map { it.index } shouldBe listOf(0, 1, 2)
    passes.map { it.length } shouldBe lengths
  }

  @Test
  fun `case two of the looping suite alternates its two clips until the run is covered`() {
    val passes = passesCovering(LoopingCases.PAIR_LENGTHS, LoopingCases.PRIMARY_RUN - LoopingCases.PAIR_START)

    passes.map { it.index } shouldBe listOf(0, 1, 0, 1, 0, 1, 0)
    passes.map { it.offset } shouldBe
      listOf(
        Duration.ZERO,
        1_100.milliseconds,
        2_000.milliseconds,
        3_100.milliseconds,
        4_000.milliseconds,
        5_100.milliseconds,
        6_000.milliseconds,
      )
    passes.map { it.length } shouldBe
      listOf(
        1_100.milliseconds,
        900.milliseconds,
        1_100.milliseconds,
        900.milliseconds,
        1_100.milliseconds,
        900.milliseconds,
        800.milliseconds,
      )
  }

  @Test
  fun `case three of the looping suite lays three whole passes and a cut one`() {
    val passes = passesCovering(LoopingCases.VIDEO_LENGTHS, LoopingCases.UNDERLAY_RUN)

    passes.map { it.index } shouldBe listOf(0, 0, 0, 0)
    passes.map { it.offset } shouldBe
      listOf(Duration.ZERO, 1_500.milliseconds, 3_000.milliseconds, 4_500.milliseconds)
    passes.map { it.length } shouldBe
      listOf(1_500.milliseconds, 1_500.milliseconds, 1_500.milliseconds, 800.milliseconds)
  }

  @Test
  fun `passes laid end to end cover slots that meet and add up to where the run ends`() {
    val fill = 7_300.milliseconds
    val slots =
      passesCovering(listOf(1_700.milliseconds), fill).map { pass ->
        outputSlotsOf(TimeRange.of(pass.offset, pass.offset + pass.length), frameRate = FrameRate.of(25))
      }

    slots shouldBe listOf(0L..42L, 43L..84L, 85L..127L, 128L..169L, 170L..182L)
    slots.zipWithNext().forEach { (left, right) -> right.first shouldBe left.last + 1 }
    slots.first().first shouldBe 0
    slots.last().last + 1 shouldBe 183
  }

  @Test
  fun `a run with nothing in it and a fill with nothing to cover both lay nothing`() {
    passesCovering(emptyList(), 3.seconds).shouldBeEmpty()
    passesCovering(listOf(Duration.ZERO), 3.seconds).shouldBeEmpty()
    passesCovering(listOf(1.seconds), Duration.ZERO).shouldBeEmpty()
    passesCovering(listOf(1.seconds), -1.seconds).shouldBeEmpty()
  }

  @Test
  fun `the count agrees with what laying the same run gives`() {
    listOf(
      listOf(1.seconds) to 2_500.milliseconds,
      listOf(1.seconds) to 3.seconds,
      listOf(1_100.milliseconds, 900.milliseconds) to 7.seconds,
      listOf(1_100.milliseconds, 900.milliseconds, 700.milliseconds) to 11_300.milliseconds,
      listOf(1.seconds, Duration.ZERO) to 2_500.milliseconds,
      LoopingCases.PAIR_LENGTHS to LoopingCases.PRIMARY_RUN - LoopingCases.PAIR_START,
    ).forEach { (lengths, fill) ->
      passCountCovering(lengths, fill) shouldBe passesCovering(lengths, fill).size
    }
  }

  @Test
  fun `the count is exact either side of the ceiling`() {
    val pass = 50.milliseconds

    passCountCovering(listOf(pass), pass * (MAX_LAID_PASSES - 1)) shouldBe MAX_LAID_PASSES - 1
    passCountCovering(listOf(pass), pass * MAX_LAID_PASSES) shouldBe MAX_LAID_PASSES
    passCountCovering(listOf(pass), pass * MAX_LAID_PASSES + 1.milliseconds) shouldBe MAX_LAID_PASSES + 1
  }

  @Test
  fun `a fifty millisecond loop under a ten minute composition is counted rather than laid`() {
    passCountCovering(listOf(50.milliseconds), 10.minutes) shouldBe 12_000
  }

  @Test
  fun `a run with nothing in it and a fill with nothing to cover both count nothing`() {
    passCountCovering(emptyList(), 3.seconds) shouldBe 0
    passCountCovering(listOf(Duration.ZERO), 3.seconds) shouldBe 0
    passCountCovering(listOf(1.seconds), Duration.ZERO) shouldBe 0
    passCountCovering(listOf(1.seconds), -1.seconds) shouldBe 0
  }

  @Test
  fun overlappedPassesOpenAtTheirOffsetsAndKeepTheirLengths() {
    val lengths = listOf(4.seconds, 6.seconds, 5.seconds)
    val overlaps = listOf(Duration.ZERO, 1.seconds, 500.milliseconds)
    val run = runLengthOf(looping = false, start = Duration.ZERO, lengths, overlaps, duration = Duration.ZERO)

    val passes = passesCovering(lengths, overlaps, run)

    run shouldBe 13_500.milliseconds
    passes.map { it.index } shouldBe listOf(0, 1, 2)
    passes.map { it.offset } shouldBe listOf(Duration.ZERO, 3.seconds, 8_500.milliseconds)
    passes.map { it.length } shouldBe lengths
    passCountCovering(lengths, overlaps, run) shouldBe 3
  }

  @Test
  fun theTwoArgumentFormsMatchZeroOverlaps() {
    val lengths = listOf(1_100.milliseconds, 900.milliseconds)
    val zeros = listOf(Duration.ZERO, Duration.ZERO)

    passesCovering(lengths, 7.seconds).map { Triple(it.index, it.offset, it.length) } shouldBe
      passesCovering(lengths, zeros, 7.seconds).map { Triple(it.index, it.offset, it.length) }
    passCountCovering(lengths, 7.seconds) shouldBe passCountCovering(lengths, zeros, 7.seconds)
    runLengthOf(false, Duration.ZERO, lengths, 9.seconds) shouldBe
      runLengthOf(false, Duration.ZERO, lengths, zeros, 9.seconds)
  }

  @Test
  fun aLoopRunsFromItsStartToTheEndOfTheComposition() {
    runLengthOf(true, 2.seconds, listOf(4.seconds), listOf(1.seconds), 10.seconds) shouldBe 8.seconds
  }

  @Test
  fun onALoopEachClipOpensItsOffsetPlusWholePeriods() {
    val lengths = listOf(4.seconds, 6.seconds, 5.seconds)
    val overlaps = listOf(1.seconds, Duration.ZERO, 500.milliseconds)
    val offsets = clipOffsetsOf(lengths, overlaps)
    val period = 13_500.milliseconds

    val passes = passesCovering(lengths, overlaps, 60.seconds)

    passes.filter { it.offset in (period * 2)..<(period * 3) }.map { it.index to it.offset } shouldBe
      lengths.indices.map { it to offsets[it] + period * 2 }
  }

  @Test
  fun aFillThatCutsAPassInsideAWindowIsCountedAsLaid() {
    val lengths = listOf(4.seconds, 6.seconds, 5.seconds)
    val overlaps = listOf(1.seconds, Duration.ZERO, 500.milliseconds)

    listOf(20.seconds, 17_500.milliseconds, 17_501.milliseconds, 31.seconds, 41.seconds).forEach { fill ->
      passCountCovering(lengths, overlaps, fill) shouldBe passesCovering(lengths, overlaps, fill).size
    }
    passesCovering(lengths, overlaps, 20.seconds).last().length shouldBe 2_500.milliseconds
  }

  @Test
  fun aSingleLoopingClipWithHalfItsLengthOfOverlapLaysEveryHalfLength() {
    val lengths = listOf(4.seconds)
    val overlaps = listOf(2.seconds)

    val passes = passesCovering(lengths, overlaps, 7.seconds)

    passes.map { it.offset } shouldBe listOf(Duration.ZERO, 2.seconds, 4.seconds, 6.seconds)
    passes.map { it.length } shouldBe listOf(4.seconds, 4.seconds, 3.seconds, 1.seconds)
    passCountCovering(lengths, overlaps, 7.seconds) shouldBe passes.size
  }

  @Test
  fun anOverlappedRunThatAddsUpToNothingLaysNothing() {
    passesCovering(listOf(2.seconds), listOf(2.seconds), 5.seconds).shouldBeEmpty()
    passCountCovering(listOf(2.seconds), listOf(2.seconds), 5.seconds) shouldBe 0
  }
}
