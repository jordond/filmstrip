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

class AndroidFrameGridExportMediaTest : AndroidExportCase() {
  @Test
  fun loopsAVideoPrimaryUnderALongerAudioTrack() =
    runTest(timeout = TIMEOUT) {
      val bedFile = probe.fixtureFile(CLIP_BED)
      val toneFile = probe.fixtureFile(CLIP_LONG)
      val spec = ExportSpec(heightPx = 240)
      val edit =
        Composition(
          listOf(
            Track(
              clips = listOf(Clip(MediaSource.ofPath(bedFile.path), trim = LoopingCases.VIDEO_TRIM)),
              looping = true,
            ),
            Track(
              clips =
                listOf(
                  Clip(
                    MediaSource.ofPath(toneFile.path),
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

      assertRunsFor(probe.infoOf(MediaSource.ofPath(file.path)), written, tones, plan)
    }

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

  @Test
  fun aLoopingClipWhoseSourceEndsInsideItsLastFrameHoldsThatFrameIntoItsLastSlot() =
    runTest(timeout = TIMEOUT) {
      val fixture = probe.fixtureFile(CLIP)
      val underlay = probe.fixture(CLIP_LONG)
      val short = File(probe.context.cacheDir, SHORT_CLIP)
      val lastFrame = writePictureEndingInsideItsLastFrame(fixture, short, SHORT_LAST_FRAME_LASTS)
      val length = probe.infoOf(MediaSource.ofPath(short.path)).duration
      withClue("the copy does not end where its last frame was cut") {
        length shouldBe lastFrame + SHORT_LAST_FRAME_LASTS
      }

      val spec = ExportSpec(heightPx = 240, frameRate = FrameRate.of(GRID_RATE))
      val edit =
        Composition(
          listOf(
            Track(clips = listOf(Clip(MediaSource.ofPath(short.path))), looping = true),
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
              clips = listOf(Clip(MediaSource.ofPath(bedFile.path), trim = LoopingCases.VIDEO_TRIM)),
              looping = true,
            ),
            Track(
              clips =
                listOf(
                  Clip(
                    MediaSource.ofPath(toneFile.path),
                    trim = TimeRange.of(Duration.ZERO, LoopingCases.UNDERLAY_RUN),
                  ),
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

  private fun Bitmap.grid(): List<Triple<Int, Int, Int>> =
    FRAME_ACROSS.flatMap { x -> FRAME_DOWN.map { y -> averageAt(x, y) } }

  private fun Bitmap.band(): List<Triple<Int, Int, Int>> = FRAME_ACROSS.map { averageAt(it, MOVING_BAND) }

  private fun spread(
    a: List<Triple<Int, Int, Int>>,
    b: List<Triple<Int, Int, Int>>,
  ): Int = a.zip(b).sumOf { (one, other) -> distance(one, other) }

  private companion object {
    const val GRID_RATE = 30

    const val OFF_GRID_RATE = 25

    val SEAMS = listOf(1_010.milliseconds, 1_020.milliseconds)

    val INSIDE_A_FRAME = 16_667.microseconds

    val FIXTURE_FRAME = 1.seconds / GRID_RATE

    const val SHORT_CLIP = "android_export_short.mp4"
    val SHORT_LAST_FRAME_LASTS = 23.milliseconds + 334.microseconds

    val FRAME_INTO = 400.milliseconds
    val FRAME_ELSEWHERE = 1_400.milliseconds

    val FRAME_ACROSS = listOf(0.2f, 0.5f, 0.8f)
    const val MOVING_BAND = 0.8f
    val FRAME_DOWN = listOf(0.2f, 0.5f, MOVING_BAND)

    const val LIT = 200

    const val FRAME_TOLERANCE = 150
  }
}
