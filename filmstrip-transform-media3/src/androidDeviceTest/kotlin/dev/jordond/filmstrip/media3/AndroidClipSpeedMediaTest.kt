package dev.jordond.filmstrip.media3

import dev.jordond.filmstrip.edit.CLIP_SPEED_RANGE
import dev.jordond.filmstrip.edit.Clip
import dev.jordond.filmstrip.edit.ClipSpeed
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.SpeedPoint
import dev.jordond.filmstrip.edit.TimeRange
import dev.jordond.filmstrip.edit.Track
import dev.jordond.filmstrip.edit.TrackContent
import dev.jordond.filmstrip.edit.audioFramesOf
import dev.jordond.filmstrip.edit.outputLengthOf
import dev.jordond.filmstrip.edit.outputSlotTime
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.export.ExportStatus
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.media.MediaOutput
import dev.jordond.filmstrip.media.MediaSink
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.transform.internal.videoSlotsOf
import io.kotest.assertions.withClue
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.ints.shouldBeInRange
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.abs
import kotlin.test.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

class AndroidClipSpeedMediaTest {
  private val probe = Media3ExportProbe()

  @Test
  fun aClipInTheMiddleOfTheRangeHoldsItsLengthAndPitch() =
    runTest(timeout = TIMEOUT) {
      assertSpeed(ClipSpeed.Constant(0.7), SHORT, 2.seconds)
      assertSpeed(ClipSpeed.Constant(1.5), SHORT, 2.seconds)
    }

  @Test
  fun aClipAtTheSlowEndOfTheRangeHoldsItsLengthAndPitch() =
    runTest(timeout = TIMEOUT) {
      assertSpeed(ClipSpeed.Constant(CLIP_SPEED_RANGE.start), SHORT, 500.milliseconds)
    }

  @Test
  fun aClipAtTheFastEndOfTheRangeHoldsItsLengthAndPitch() =
    runTest(timeout = TIMEOUT) {
      assertSpeed(ClipSpeed.Constant(CLIP_SPEED_RANGE.endInclusive), LONG, 12.seconds)
    }

  @Test
  fun aRampedClipHoldsTheLengthOfItsStepsAndItsPitch() =
    runTest(timeout = TIMEOUT) {
      val ramp =
        ClipSpeed.Ramp(listOf(SpeedPoint(Duration.ZERO, 1.0), SpeedPoint(1.seconds, 0.25), SpeedPoint(2.seconds, 1.0)))
      assertSpeed(ramp, SHORT, 2.seconds)
    }

  @Test
  fun aHeldTailUnderAClipAtSpeedRunsToTheEndOfTheBed() =
    runTest(timeout = TIMEOUT) {
      val primary = Clip(probe.fixture(SHORT), TimeRange.of(Duration.ZERO, 1.seconds), speed = ClipSpeed.Constant(1.5))
      val bed = Track(listOf(Clip(probe.fixture(BED))), content = TrackContent.Audio)
      val edit = Composition(listOf(Track(listOf(primary)), bed))

      val file = exported(edit)
      val times = videoSampleTimes(file)
      val written = probe.infoOf(MediaSource.ofPath(file.path)).duration

      withClue("the last frame sat at ${times.last()} of a clip of ${primary.duration}") {
        ((times.last() - checkNotNull(primary.duration)).absoluteValue <= TAIL_TOLERANCE).shouldBeTrue()
      }
      withClue("the file ran $written under a three second bed") {
        ((written - BED_LENGTH).absoluteValue <= TAIL_TOLERANCE).shouldBeTrue()
      }
    }

  @Test
  fun aSequenceOfClipsAtSpeedKeepsEverySeamOnItsSharedTime() =
    runTest(timeout = TIMEOUT) {
      val speeds = listOf(0.7, 1.5, 0.7, 1.5)
      val clips =
        speeds.mapIndexed { index, speed ->
          val fixture = if (index % 2 == 0) SHORT else BED
          Clip(probe.fixture(fixture), TimeRange.of(Duration.ZERO, 1.seconds), speed = ClipSpeed.Constant(speed))
        }

      val file = exported(Composition(listOf(Track(clips))))
      val audio = decodeAudio(file)

      var opens = Duration.ZERO
      speeds.dropLast(1).forEachIndexed { index, speed ->
        opens += outputLengthOf(1.seconds, speed)
        val incomingHz = if (index % 2 == 0) BED_HZ else PRIMARY_HZ
        val outgoingHz = if (index % 2 == 0) PRIMARY_HZ else BED_HZ
        val found = seamOf(audio, opens, incomingHz, outgoingHz)
        withClue("seam $index landed at $found against $opens") {
          ((found - opens).absoluteValue <= SEAM_TOLERANCE).shouldBeTrue()
        }
      }
      assertAudioLength(audio, opens + outputLengthOf(1.seconds, speeds.last()))
      file.delete()
    }

  @Test
  fun aTrimmedClipAtSpeedOneOpensOnItsTrimStart() =
    runTest(timeout = TIMEOUT) {
      assertAudioOpensOnTrimStart(1.0)
    }

  @Test
  fun aTrimmedClipInTheMiddleOfTheRangeOpensOnItsTrimStart() =
    runTest(timeout = TIMEOUT) {
      assertAudioOpensOnTrimStart(0.5)
    }

  @Test
  fun aTrimmedClipAtTheSlowEndOfTheRangeOpensOnItsTrimStart() =
    runTest(timeout = TIMEOUT) {
      assertAudioOpensOnTrimStart(CLIP_SPEED_RANGE.start)
    }

  @Test
  fun aTrimmedFastClipOpensOnItsTrimStart() =
    runTest(timeout = TIMEOUT) {
      assertAudioOpensOnTrimStart(2.0)
    }

  @Test
  fun aTrimmedClipAtTheFastEndOfTheRangeOpensOnItsTrimStart() =
    runTest(timeout = TIMEOUT) {
      assertAudioOpensOnTrimStart(CLIP_SPEED_RANGE.endInclusive)
    }

  @Test
  fun aSlowedClipIsLoudToItsEndWhereverItsDecodeOpens() =
    runTest(timeout = TIMEOUT) {
      val speed = CLIP_SPEED_RANGE.start
      listOf(Duration.ZERO, 10.milliseconds, 30.milliseconds, 200.milliseconds).forEach { start ->
        val run = loudRunOf(TimeRange.of(start, start + TRIM_LENGTH), speed)
        val length = audioFramesOf(outputLengthOf(TRIM_LENGTH, speed), run.sampleRate)
        withClue("trimmed from $start the audio was last loud at frame ${run.last} of a length of $length") {
          (abs(length - run.last) <= run.sampleRate / OUTPUT_RATE).shouldBeTrue()
        }
      }
    }

  private suspend fun assertAudioOpensOnTrimStart(speed: Double) {
    val onset = loudRunOf(TimeRange.of(Duration.ZERO, TRIM_LENGTH), CLIP_SPEED_RANGE.start)
    TRIM_STARTS.forEach { start ->
      val loud = loudRunOf(TimeRange.of(start, start + TRIM_LENGTH), speed)
      withClue(
        "speed $speed trimmed from $start was first loud at frame ${loud.first} against ${onset.first} from zero",
      ) {
        (abs(loud.first - onset.first) <= onset.sampleRate / OUTPUT_RATE).shouldBeTrue()
      }
    }
  }

  private suspend fun loudRunOf(
    trim: TimeRange,
    speed: Double,
  ): LoudRun {
    val clip = Clip(probe.fixture(SHORT), trim, speed = ClipSpeed.Constant(speed))
    val file = exported(compositionHearing(clip, probe.fixture(SHORT), FrameRate.of(OUTPUT_RATE)))
    val audio = decodeAudio(file)
    file.delete()
    return LoudRun(
      first = audio.samples.indexOfFirst { abs(it) > LOUD },
      last = audio.samples.indexOfLast { abs(it) > LOUD },
      sampleRate = audio.sampleRate,
    )
  }

  private class LoudRun(
    val first: Int,
    val last: Int,
    val sampleRate: Int,
  )

  private fun seamOf(
    audio: DecodedAudio,
    expected: Duration,
    incomingHz: Int,
    outgoingHz: Int,
  ): Duration {
    var at = expected - SEAM_SEARCH
    while (at < expected + SEAM_SEARCH) {
      if (audio.amplitudeOver(at, SEAM_WINDOW, incomingHz) > audio.amplitudeOver(at, SEAM_WINDOW, outgoingHz)) {
        return at + SEAM_WINDOW / 2
      }
      at += SEAM_STEP
    }
    throw AssertionError("no seam within $SEAM_SEARCH of $expected")
  }

  private suspend fun assertSpeed(
    speed: ClipSpeed,
    fixture: String,
    sourceLength: Duration,
  ) {
    val clip = Clip(probe.fixture(fixture), TimeRange.of(Duration.ZERO, sourceLength), speed = speed)
    val length = outputLengthOf(Duration.ZERO, sourceLength, speed)
    clip.duration shouldBe length

    val file = exported(Composition(listOf(Track(listOf(clip)))))

    val times = videoSampleTimes(file)
    val ends = videoTrackLength(file)
    val lastSlotEnds = outputSlotTime(videoSlotsOf(length, FrameRate.of(OUTPUT_RATE)), FrameRate.of(OUTPUT_RATE))
    withClue("speed $speed video ran to $ends of a clip whose slots end at $lastSlotEnds") {
      ((ends - lastSlotEnds).absoluteValue <= TRACK_END_TOLERANCE).shouldBeTrue()
    }
    withClue("speed $speed did not write a frame on every slot: $times") {
      times shouldBe
        (0L until videoSlotsOf(length, FrameRate.of(OUTPUT_RATE))).map { outputSlotTime(it, FrameRate.of(OUTPUT_RATE)) }
    }

    val audio = decodeAudio(file)
    assertAudioLength(audio, length)
    val middle = length / 2 - TONE_WINDOW / 2
    val dominant = (MIN_HZ..MAX_HZ step HZ_STEP).maxBy { audio.amplitudeOver(middle, TONE_WINDOW, it) }
    withClue("speed $speed peaked at $dominant Hz over a source tone of $PRIMARY_HZ Hz") {
      dominant shouldBeInRange (PRIMARY_HZ - HZ_STEP)..(PRIMARY_HZ + HZ_STEP)
    }
    file.delete()
  }

  private fun assertAudioLength(
    audio: DecodedAudio,
    length: Duration,
  ) {
    withClue("wrote ${audio.duration} of audio for a length of $length") {
      val over = audio.duration - length
      (over >= -AUDIO_TOLERANCE && over <= AAC_TAIL + AUDIO_TOLERANCE).shouldBeTrue()
    }
  }

  private suspend fun exported(edit: Composition): File {
    val statuses =
      withContext(Dispatchers.Default) { probe.filmstrip.export(edit, ExportSpec(), MediaSink.temporary()).toList() }
    val finished = statuses.last()
    if (finished is ExportStatus.Failure) throw AssertionError("export failed: ${finished.error.message}")
    val written = finished.shouldBeInstanceOf<ExportStatus.Success>().output
    return File(written.shouldBeInstanceOf<MediaOutput.File>().path)
  }

  private companion object {
    val TIMEOUT = 3.minutes
    const val OUTPUT_RATE = 30
    const val SHORT = "android_export_a.mp4"
    const val LONG = "android_export_long.mp4"
    const val BED = "tone_bed_880.mp4"
    val BED_LENGTH = 3.seconds
    val TAIL_TOLERANCE = 100.milliseconds
    val AUDIO_TOLERANCE = 1.milliseconds

    val TRACK_END_TOLERANCE = 1.milliseconds
    val AAC_TAIL = 1.seconds * 1_536 / 48_000
    val SEAM_TOLERANCE = 10.milliseconds
    val TONE_WINDOW = 100.milliseconds
    const val PRIMARY_HZ = 440
    const val BED_HZ = 880
    val SEAM_SEARCH = 200.milliseconds
    val SEAM_WINDOW = 10.milliseconds
    val SEAM_STEP = 1.milliseconds
    const val MIN_HZ = 100
    const val MAX_HZ = 2_000
    const val HZ_STEP = 20
    const val LOUD = 0.05f
    val TRIM_LENGTH = 125.milliseconds

    val TRIM_STARTS = listOf(200.milliseconds, 210.milliseconds, 192.milliseconds)
  }
}
