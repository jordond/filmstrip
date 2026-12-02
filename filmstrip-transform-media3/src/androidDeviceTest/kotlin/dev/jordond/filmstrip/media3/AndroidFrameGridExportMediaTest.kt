package dev.jordond.filmstrip.media3

import android.graphics.Bitmap
import dev.jordond.filmstrip.edit.Clip
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.TimeRange
import dev.jordond.filmstrip.edit.Track
import dev.jordond.filmstrip.edit.TrackContent
import dev.jordond.filmstrip.edit.outputSlotOf
import dev.jordond.filmstrip.edit.outputSlotTime
import dev.jordond.filmstrip.edit.outputSlotsOf
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.media3.Media3ExportProbe.Companion.CLIP
import dev.jordond.filmstrip.media3.Media3ExportProbe.Companion.CLIP_B
import dev.jordond.filmstrip.media3.Media3ExportProbe.Companion.TIMEOUT
import dev.jordond.filmstrip.test.LoopingCases
import dev.jordond.filmstrip.test.eightBitFrameAt
import io.kotest.assertions.withClue
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.test.runTest
import java.io.File
import kotlin.test.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.microseconds
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/**
 * Exports read back sample by sample: every clip, seam and loop pass has to land on the slots of the output
 * frame grid.
 */
class AndroidFrameGridExportMediaTest : AndroidExportCase() {
  /**
   * A looping video primary under a longer audio-only track, so what repeats is the picture as well
   * as the tone.
   *
   * The audio track is the one that fixes the composition's length, which puts three whole passes
   * and a cut one under it. The frame is read the same distance into two different passes, where the
   * same instant of the source has to come back, since a primary that stopped after its first pass
   * leaves the fill color there instead.
   */
  @Test
  fun loopsAVideoPrimaryUnderALongerAudioTrack() =
    runTest(timeout = TIMEOUT) {
      val bedFile = probe.fixtureFile(CLIP_BED)
      val toneFile = probe.fixtureFile(CLIP_LONG)
      val spec = ExportSpec(heightPx = 240)
      // The primary track is the looping one here, which the builder has no verb for.
      val edit =
        Composition(
          listOf(
            Track(
              clips = listOf(Clip(MediaSource.of(bedFile.path), trim = LoopingCases.VIDEO_TRIM)),
              looping = true,
            ),
            Track(
              clips =
                listOf(
                  Clip(
                    MediaSource.of(toneFile.path),
                    trim = TimeRange.of(Duration.ZERO, LoopingCases.UNDERLAY_RUN),
                  ),
                ),
              content = TrackContent.Audio,
            ),
          ),
        )

      val lowered = lowered(edit, spec)
      val laid = lowered.tracks[0].clips
      lowered.tracks[0].pinSchedule(LoopingCases.VIDEO_LENGTHS, lowered.duration)
      val underlay = lowered.tracks[1].clips.single()
      val tones = sourceTones(toneFile, bedFile)

      val plan = probe.plan(edit, spec)
      val file = probe.export(plan)
      val written = decodeAudio(file)

      val early = written.amplitudeOver(EARLY_AT, LOOP_WINDOW, PRIMARY_HZ)
      withClue("the audio-only track reads $early at $EARLY_AT") { (early > tones.primary * AUDIBLE) shouldBe true }
      LoopingCases.VIDEO_READINGS.forEach { written.readBed(laid, it, tones, underlay) }

      // The same distance into two passes is the same instant of the source, so the two frames are
      // the same picture unless the primary stopped repeating. A third frame at a different instant
      // of the source is what says the band being compared moves at all, since a run that froze on
      // one frame would match itself everywhere.
      val repeated = eightBitFrameAt(file, laid[LoopingCases.VIDEO_READINGS.first().pass].span.start + FRAME_INTO)
      val first = eightBitFrameAt(file, laid.first().span.start + FRAME_INTO)
      val elsewhere = eightBitFrameAt(file, laid.first().span.start + FRAME_ELSEWHERE)
      withClue("the frame a pass past the first reads ${repeated.grid()}, which is the fill and not the clip") {
        (repeated.grid().maxOf(::luminance) > LIT) shouldBe true
      }
      repeated.grid().zip(first.grid()).forEach { (later, opening) ->
        withClue(
          "a repeated frame reads $later where the first pass reads $opening at the same instant of the source",
        ) {
          (distance(later, opening) <= FRAME_TOLERANCE) shouldBe true
        }
      }
      val sameInstant = spread(repeated.band(), first.band())
      val otherInstant = spread(repeated.band(), elsewhere.band())
      withClue(
        "the moving band reads $otherInstant apart at a different instant of the source and " +
          "$sameInstant apart at the same one, so it is not moving and the comparison says nothing",
      ) {
        (otherInstant > sameInstant + FRAME_TOLERANCE) shouldBe true
      }

      assertRunsFor(probe.infoOf(MediaSource.of(file.path)), written, tones, plan)
    }

  /**
   * Two clips meeting between two slots, read off the samples the file carries.
   *
   * A seam 10ms past a slot rounds back onto it and one 20ms past rounds on to the next, so between them they cover
   * both ways a boundary lands. Every sample sits on a slot, the file holds one sample for each, and the second clip
   * first shows on the slot its span opens on.
   */
  @Test
  fun twoClipsMeetOnTheSlotTheirSeamLandsOn() =
    runTest(timeout = TIMEOUT) {
      val first = probe.fixture(CLIP)
      val second = probe.fixture(CLIP_B)

      SEAMS.forEach { seam ->
        val edit =
          Composition(
            listOf(
              Track(
                listOf(
                  Clip(first, trim = TimeRange.of(Duration.ZERO, seam)),
                  Clip(second, trim = TimeRange.of(Duration.ZERO, 1.seconds)),
                ),
              ),
            ),
          )

        assertLaidOnTheGrid(edit, ExportSpec(heightPx = 240, frameRate = FrameRate.of(GRID_RATE)))
      }
    }

  /**
   * A clip cut part way into a source frame, which media3 opens on the frame after the cut.
   *
   * The clip decodes a partial frame short of the slots it covers, so its last frame is held for the difference and the
   * next clip still opens on its own slot rather than that much early.
   */
  @Test
  fun aClipCutInsideAFrameHoldsItsLastFrameSoTheNextOneOpensOnItsSlot() =
    runTest(timeout = TIMEOUT) {
      val first = probe.fixture(CLIP)
      val second = probe.fixture(CLIP_B)
      val edit =
        Composition(
          listOf(
            Track(
              listOf(
                Clip(first, trim = TimeRange.of(INSIDE_A_FRAME, INSIDE_A_FRAME + 1.seconds)),
                Clip(second, trim = TimeRange.of(Duration.ZERO, 1.seconds)),
              ),
            ),
          ),
        )

      assertLaidOnTheGrid(edit, ExportSpec(heightPx = 240, frameRate = FrameRate.of(GRID_RATE)))
    }

  /**
   * A looping clip whose source ends part way into its last frame, so a pass covers slots past the end of what it
   * decodes.
   *
   * The source is cut from a fixture so its last frame sits in the last slot a pass covers and ends before that slot
   * does. The frame is held to fill the slot, the next pass opens on the slot after, and the file carries one sample
   * for every slot. The middle pass is the one read, since it is where a pass that ran short would have moved
   * everything after it.
   */
  @Test
  fun aLoopingClipWhoseSourceEndsInsideItsLastFrameHoldsThatFrameIntoItsLastSlot() =
    runTest(timeout = TIMEOUT) {
      val fixture = probe.fixtureFile(CLIP)
      val underlay = probe.fixture(CLIP_LONG)
      val short = File(probe.context.cacheDir, SHORT_CLIP)
      val lastFrame = writePictureEndingInsideItsLastFrame(fixture, short, SHORT_LAST_FRAME_LASTS)
      val length = probe.infoOf(MediaSource.of(short.path)).duration
      withClue("the copy does not end where its last frame was cut") {
        length shouldBe lastFrame + SHORT_LAST_FRAME_LASTS
      }

      val spec = ExportSpec(heightPx = 240, frameRate = FrameRate.of(GRID_RATE))
      val edit =
        Composition(
          listOf(
            Track(clips = listOf(Clip(MediaSource.of(short.path))), looping = true),
            Track(
              clips = listOf(Clip(underlay, trim = TimeRange.of(Duration.ZERO, length * 3))),
              content = TrackContent.Audio,
            ),
          ),
        )
      val laid = lowered(edit, spec).tracks[0].clips
      val heldSlots = outputSlotsOf(laid[0].span, FrameRate.of(GRID_RATE))
      withClue(
        "the first pass covers slots $heldSlots, which have to reach past its $length and end on its last frame",
      ) {
        (
          outputSlotTime(
            heldSlots.last + 1,
            FrameRate.of(GRID_RATE),
          ) > length && outputSlotOf(lastFrame, FrameRate.of(GRID_RATE)) == heldSlots.last
        ) shouldBe
          true
      }

      val file = probe.export(probe.plan(edit, spec))

      assertOneSampleOnEverySlot(
        videoSampleTimes(file),
        outputSlotOf(laid.last().span.endExclusive!!, FrameRate.of(GRID_RATE)),
        FrameRate.of(GRID_RATE),
      )
      val opens = outputSlotsOf(laid[1].span, FrameRate.of(GRID_RATE)).first
      val held = eightBitFrameAt(file, outputSlotTime(opens - 1, FrameRate.of(GRID_RATE))).band()
      withClue("the slot before the second pass does not hold the source's last frame") {
        (
          spread(held, eightBitFrameAt(short, lastFrame).band()) <
            spread(held, eightBitFrameAt(short, lastFrame - FIXTURE_FRAME).band())
        ) shouldBe true
      }
      val secondOpening = eightBitFrameAt(file, outputSlotTime(opens, FrameRate.of(GRID_RATE))).band()
      withClue("the second pass does not open with the source's first frame on its own slot") {
        (spread(secondOpening, eightBitFrameAt(file, Duration.ZERO).band()) < spread(secondOpening, held)) shouldBe true
      }
    }

  /**
   * The looping primary of [loopsAVideoPrimaryUnderALongerAudioTrack] at a rate its passes do not divide.
   *
   * A pass is 37.5 slots at 25 fps, so the passes open on alternately rounded slots, each on the one its span's start
   * lands on. The audio-only track under it is exact, so its tone still reads at the exact instants the plan puts each
   * pass's sound at.
   */
  @Test
  fun aLoopingPrimaryOpensEveryPassOnTheSlotItsStartLandsOn() =
    runTest(timeout = TIMEOUT) {
      val bedFile = probe.fixtureFile(CLIP_BED)
      val toneFile = probe.fixtureFile(CLIP_LONG)
      val spec = ExportSpec(heightPx = 240, frameRate = FrameRate.of(OFF_GRID_RATE))
      val edit =
        Composition(
          listOf(
            Track(
              clips = listOf(Clip(MediaSource.of(bedFile.path), trim = LoopingCases.VIDEO_TRIM)),
              looping = true,
            ),
            Track(
              clips =
                listOf(
                  Clip(MediaSource.of(toneFile.path), trim = TimeRange.of(Duration.ZERO, LoopingCases.UNDERLAY_RUN)),
                ),
              content = TrackContent.Audio,
            ),
          ),
        )

      val lowered = lowered(edit, spec)
      val laid = lowered.tracks[0].clips
      val underlay = lowered.tracks[1].clips.single()
      val tones = sourceTones(toneFile, bedFile)

      val file = probe.export(probe.plan(edit, spec))

      val times = videoSampleTimes(file)
      laid.drop(1).forEach { pass ->
        val opens =
          outputSlotTime(outputSlotOf(pass.span.start, FrameRate.of(OFF_GRID_RATE)), FrameRate.of(OFF_GRID_RATE))
        withClue("the pass laid at ${pass.span.start} does not open on its slot at $opens") {
          (opens in times) shouldBe true
        }
      }
      val written = decodeAudio(file)
      LoopingCases.VIDEO_READINGS.forEach { written.readBed(laid, it, tones, underlay) }
    }

  /**
   * Asserts [times] holds exactly one sample on each of the first [slots] slots at [rate].
   */
  private fun assertOneSampleOnEverySlot(
    times: List<Duration>,
    slots: Long,
    rate: FrameRate,
  ) {
    withClue("the file carries ${times.size} samples for $slots slots: $times") { times.size.toLong() shouldBe slots }
    times.forEachIndexed { slot, time ->
      withClue("sample $slot is off its slot: $times") { time shouldBe outputSlotTime(slot.toLong(), rate) }
    }
  }

  /**
   * Exports [edit] and reads its one track's seams off the file.
   *
   * Every sample sits on a slot and the file holds one for each slot the track covers. At each seam the slot before
   * shows the clip before and the slot it opens on shows the clip after, told apart by which of the two clips' middles
   * the frame reads closer to.
   */
  private suspend fun assertLaidOnTheGrid(
    edit: Composition,
    spec: ExportSpec,
  ) {
    val rate = spec.frameRate.shouldNotBeNull()
    val laid = lowered(edit, spec).tracks.single().clips
    val file = probe.export(probe.plan(edit, spec))

    val times = videoSampleTimes(file)
    assertOneSampleOnEverySlot(times, outputSlotOf(laid.last().span.endExclusive!!, rate), rate)

    laid.zipWithNext().forEach { (before, after) ->
      val opens = outputSlotsOf(after.span, rate).first
      val middleBefore = eightBitFrameAt(file, before.span.start + before.outputDuration / 2).grid()
      val middleAfter = eightBitFrameAt(file, after.span.start + after.outputDuration / 2).grid()
      val last = eightBitFrameAt(file, outputSlotTime(opens - 1, rate)).grid()
      val first = eightBitFrameAt(file, outputSlotTime(opens, rate)).grid()
      withClue("slot ${opens - 1} does not show the clip before the seam") {
        (spread(last, middleBefore) < spread(last, middleAfter)) shouldBe true
      }
      withClue("slot $opens does not show the clip after the seam") {
        (spread(first, middleAfter) < spread(first, middleBefore)) shouldBe true
      }
    }
  }

  /**
   * A grid of patch averages over the frame, so a claim about the picture is not made from one pixel
   * that chroma subsampling could have moved anywhere.
   */
  private fun Bitmap.grid(): List<Triple<Int, Int, Int>> =
    FRAME_ACROSS.flatMap { x -> FRAME_DOWN.map { y -> averageAt(x, y) } }

  /**
   * The row of patches across the one band of the test pattern that moves between frames.
   */
  private fun Bitmap.band(): List<Triple<Int, Int, Int>> = FRAME_ACROSS.map { averageAt(it, MOVING_BAND) }

  /**
   * How far apart two rows of patches read, summed over the row.
   */
  private fun spread(
    a: List<Triple<Int, Int, Int>>,
    b: List<Triple<Int, Int, Int>>,
  ): Int = a.zip(b).sumOf { (one, other) -> distance(one, other) }

  private companion object {
    // The fixtures' own rate, so every frame of a clip can land on a slot of its own.
    const val GRID_RATE = 30

    // A rate that a pass of LoopingCases.VIDEO_TRIM is not a whole number of slots at.
    const val OFF_GRID_RATE = 25

    // A seam just past a slot and one just short of the next, which round opposite ways.
    val SEAMS = listOf(1_010.milliseconds, 1_020.milliseconds)

    // Half way between the fixture's first two frames.
    val INSIDE_A_FRAME = 16_667.microseconds

    // One frame of a GRID_RATE fixture.
    val FIXTURE_FRAME = 1.seconds / GRID_RATE

    // A copy of CLIP that ends on its second sync sample, which lasts less than a frame. Past half a
    // slot, so the slot it sits in is the last one a pass covers, and short of the slot's end.
    const val SHORT_CLIP = "android_export_short.mp4"
    val SHORT_LAST_FRAME_LASTS = 23.milliseconds + 334.microseconds

    // How far into a pass the two matching frames are read. The same distance into two passes is
    // the same instant of the source, so the pictures have to match. FRAME_ELSEWHERE is a second
    // instant of the source, a whole second away inside the first pass, that they both have to
    // differ from.
    val FRAME_INTO = 400.milliseconds
    val FRAME_ELSEWHERE = 1_400.milliseconds

    // Where the frame is sampled, as fractions of a 320x240 output. The color bars across the top
    // and the block in the middle hold still between frames of the source; the digits the pattern
    // counts with sit around the middle and the one band that sweeps is near the bottom, which is
    // MOVING_BAND and the only row that can tell two instants of the source apart.
    val FRAME_ACROSS = listOf(0.2f, 0.5f, 0.8f)
    const val MOVING_BAND = 0.8f
    val FRAME_DOWN = listOf(0.2f, 0.5f, MOVING_BAND)

    // The three channels summed, out of 765. The fill is black, so a frame carrying any of the
    // pattern clears this comfortably and a frame of fill cannot.
    const val LIT = 200

    // Two encodes of one source frame differ by rounding and by what the encoder spent its bits on,
    // and by nothing like the gap between a picture and a flat color.
    const val FRAME_TOLERANCE = 150
  }
}
