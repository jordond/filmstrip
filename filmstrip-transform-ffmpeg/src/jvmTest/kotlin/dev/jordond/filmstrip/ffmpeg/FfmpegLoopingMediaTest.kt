package dev.jordond.filmstrip.ffmpeg

import dev.jordond.filmstrip.edit.AudioLevel
import dev.jordond.filmstrip.edit.TimeRange
import dev.jordond.filmstrip.edit.TrackContent
import dev.jordond.filmstrip.edit.audioFramesOf
import dev.jordond.filmstrip.edit.compositionOf
import dev.jordond.filmstrip.export.ExportPlan
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.export.ExportStatus
import dev.jordond.filmstrip.ffmpeg.support.ExportConstants.AUDIO_SAMPLE_RATE
import dev.jordond.filmstrip.ffmpeg.support.ExportConstants.BED_GAIN
import dev.jordond.filmstrip.ffmpeg.support.ExportConstants.BED_HZ
import dev.jordond.filmstrip.ffmpeg.support.ExportConstants.BED_START
import dev.jordond.filmstrip.ffmpeg.support.ExportConstants.FIXTURE_READING
import dev.jordond.filmstrip.ffmpeg.support.ExportConstants.PRIMARY_HZ
import dev.jordond.filmstrip.ffmpeg.support.ExportConstants.QUIET_READING
import dev.jordond.filmstrip.ffmpeg.support.ExportConstants.TIMEOUT
import dev.jordond.filmstrip.ffmpeg.support.FfmpegExportFixture
import dev.jordond.filmstrip.ffmpeg.support.decodedAudio
import dev.jordond.filmstrip.ffmpeg.support.onlyClip
import dev.jordond.filmstrip.ffmpeg.support.toneAt
import dev.jordond.filmstrip.media.MediaInfo
import dev.jordond.filmstrip.media.MediaSink
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.test.LoopingCases
import dev.jordond.filmstrip.test.ToneAnalysis
import dev.jordond.filmstrip.transform.internal.passesCovering
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedClip
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedGain
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedTrack
import dev.jordond.filmstrip.transform.internal.runLengthOf
import io.kotest.assertions.withClue
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.longs.shouldBeInRange
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import java.io.File
import kotlin.math.abs
import kotlin.test.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

class FfmpegLoopingMediaTest {
  private val fixture = FfmpegExportFixture()

  @Test
  fun `mixes a looping bed under the primary at the level the plan folded`() =
    runTest(timeout = TIMEOUT) {
      if (!fixture.available()) return@runTest

      val primarySource = MediaSource.ofPath(fixture.long.absolutePath)
      val bedSource = MediaSource.ofPath(fixture.bed.absolutePath)
      val composition =
        compositionOf {
          clip(primarySource)
          track(TrackContent.Audio) {
            clip(bedSource)
            audio(AudioLevel.Volume(BED_GAIN))
            start(BED_START)
            looping()
          }
        }
      val spec = ExportSpec(heightPx = 240)

      val output = File.createTempFile("filmstrip-bed", ".mp4").also { it.delete() }
      val finished =
        fixture.filmstrip
          .export(composition, spec, MediaSink.ofPath(output.absolutePath))
          .toList()
          .last()
      if (finished is ExportStatus.Failure) error(finished.error.message)
      finished.shouldBeInstanceOf<ExportStatus.Success>()

      val tracks = fixture.plannedTracks(composition, spec, listOf(primarySource, bedSource))
      val primaryGain = tracks.first().onlyClip.gain

      val laid = tracks.last().clips
      val pass = laid.indexOfLast { it.span.start <= MIXED_READING }
      withClue("$MIXED_READING lands in pass ${pass + 1} of a ${laid.size} pass bed") { (pass >= 1).shouldBeTrue() }
      val bedGain = laid[pass].gain
      val withinBed = MIXED_READING - laid[pass].span.start

      val written = decodedAudio(output.absolutePath)
      val bedTone = decodedAudio(fixture.bed.absolutePath).toneAt(FIXTURE_READING, BED_HZ)
      val primaryTone = decodedAudio(fixture.long.absolutePath).toneAt(FIXTURE_READING, PRIMARY_HZ)

      val expected =
        (bedTone / primaryTone) * (bedGain.gainAt(withinBed) / primaryGain.gainAt(MIXED_READING))
      val measured = written.toneAt(MIXED_READING, BED_HZ) / written.toneAt(MIXED_READING, PRIMARY_HZ)
      withClue("at $MIXED_READING the bed read $measured against $expected from the folded gain") {
        (abs(measured - expected) <= ToneAnalysis.MEASURED_GAIN_TOLERANCE).shouldBeTrue()
      }

      val before = written.toneAt(QUIET_READING, BED_HZ) / written.toneAt(QUIET_READING, PRIMARY_HZ)
      withClue("the bed read $before at $QUIET_READING, before it starts") {
        (before <= ToneAnalysis.MEASURED_GAIN_TOLERANCE).shouldBeTrue()
      }

      output.delete()
    }

  @Test
  fun `measures every pass of a looping bed against the gain the plan laid`() =
    runTest(timeout = TIMEOUT) {
      if (!fixture.available()) return@runTest

      val primarySource = MediaSource.ofPath(fixture.long.absolutePath)
      val bedSource = MediaSource.ofPath(fixture.bed.absolutePath)
      val composition =
        compositionOf {
          clip(primarySource) { trim(TimeRange.of(Duration.ZERO, LoopingCases.PRIMARY_RUN)) }
          track(TrackContent.Audio) {
            clip(bedSource) { trim(LoopingCases.BED_TRIM) }
            start(LoopingCases.BED_START)
            fadeIn(LoopingCases.TRACK_FADE)
            looping()
          }
        }
      val spec = ExportSpec(heightPx = 240)

      val output = File.createTempFile("filmstrip-loop-passes", ".mp4").also { it.delete() }
      val plan = fixture.plannedRun(composition, spec)
      val written = fixture.exported(plan, output)

      val tracks = fixture.plannedTracks(composition, spec, listOf(primarySource, bedSource))
      val primaryGain = tracks.first().onlyClip.gain
      val laid = tracks.last().clips
      tracks.last().assertLaysPasses(LoopingCases.BED_LENGTHS, plan.duration)
      assertRunsFor(plan, written)
      assertFadeCarriesAcross(laid)

      val samples = decodedAudio(output.absolutePath)
      val fixtures = fixtureRatio()

      LoopingCases.BED_READINGS.forEach { (pass, into) ->
        assertBedLevel(samples, fixtures, laid[pass], primaryGain, into, "pass ${pass + 1}")
      }

      val quiet = LoopingCases.BEFORE_BED
      val before = samples.bedAgainstPrimary(quiet)
      withClue("the bed read $before at $quiet, before it starts") {
        (before <= ToneAnalysis.MEASURED_GAIN_TOLERANCE).shouldBeTrue()
      }

      output.delete()
    }

  @Test
  fun `keeps two looping clips apart at the levels the plan laid`() =
    runTest(timeout = TIMEOUT) {
      if (!fixture.available()) return@runTest

      val primarySource = MediaSource.ofPath(fixture.long.absolutePath)
      val bedSource = MediaSource.ofPath(fixture.bed.absolutePath)
      val composition =
        compositionOf {
          clip(primarySource) { trim(TimeRange.of(Duration.ZERO, LoopingCases.PRIMARY_RUN)) }
          track(TrackContent.Audio) {
            clip(bedSource) { trim(LoopingCases.LOUD_TRIM) }
            clip(bedSource) {
              trim(LoopingCases.QUIET_TRIM)
              audio(AudioLevel.Volume(LoopingCases.QUIET_VOLUME))
            }
            start(LoopingCases.PAIR_START)
            looping()
          }
        }
      val spec = ExportSpec(heightPx = 240)

      val output = File.createTempFile("filmstrip-loop-two", ".mp4").also { it.delete() }
      val plan = fixture.plannedRun(composition, spec)
      val written = fixture.exported(plan, output)

      val tracks = fixture.plannedTracks(composition, spec, listOf(primarySource, bedSource))
      val primaryGain = tracks.first().onlyClip.gain
      val laid = tracks.last().clips
      tracks.last().assertLaysPasses(LoopingCases.PAIR_LENGTHS, plan.duration)
      assertRunsFor(plan, written)

      val samples = decodedAudio(output.absolutePath)
      val fixtures = fixtureRatio()

      val (firstPass, firstInto) = LoopingCases.PAIR_READINGS.first()
      val present = samples.bedAgainstPrimary(laid[firstPass].span.start + firstInto)
      withClue("the bed read $present a pass past its own end, where it should still be playing") {
        (present > ToneAnalysis.MEASURED_GAIN_TOLERANCE).shouldBeTrue()
      }

      LoopingCases.PAIR_READINGS.forEach { (index, into) ->
        val clip = if (laid[index].sourceIndex == 0) "clip A" else "clip B"
        assertBedLevel(samples, fixtures, laid[index], primaryGain, into, "pass ${index / 2 + 1}, $clip")
      }

      output.delete()
    }

  @Test
  fun `loops a video primary under a longer audio track`() =
    runTest(timeout = TIMEOUT) {
      if (!fixture.available()) return@runTest

      val bedSource = MediaSource.ofPath(fixture.bed.absolutePath)
      val toneSource = MediaSource.ofPath(fixture.long.absolutePath)
      val composition =
        compositionOf {
          track {
            clip(bedSource) { trim(LoopingCases.VIDEO_TRIM) }
            looping()
          }
          track(TrackContent.Audio) {
            clip(toneSource) { trim(TimeRange.of(Duration.ZERO, LoopingCases.UNDERLAY_RUN)) }
          }
        }
      val spec = ExportSpec(heightPx = 240)

      val output = File.createTempFile("filmstrip-loop-video", ".mp4").also { it.delete() }
      val plan = fixture.plannedRun(composition, spec)
      val written = fixture.exported(plan, output)

      val tracks = fixture.plannedTracks(composition, spec, listOf(bedSource, toneSource))
      val toneGain = tracks.last().onlyClip.gain
      val laid = tracks.first().clips
      tracks.first().assertLaysPasses(LoopingCases.VIDEO_LENGTHS, plan.duration)
      assertRunsFor(plan, written)

      val samples = decodedAudio(output.absolutePath)
      val expected = audioFramesOf(plan.duration, AUDIO_SAMPLE_RATE)
      withClue("the mix decoded to ${samples.size} samples, where the plan runs $expected") {
        samples.size.toLong() shouldBeInRange expected..expected + AAC_FRAME_SAMPLES
      }
      val fixtures = fixtureRatio()

      LoopingCases.VIDEO_READINGS.forEach { (pass, into) ->
        assertBedLevel(samples, fixtures, laid[pass], toneGain, into, "pass ${pass + 1}")
      }

      val reference = samples.toneAt(LOOP_VIDEO_REFERENCE, PRIMARY_HZ)
      LoopingCases.VIDEO_READINGS.forEach { (pass, into) ->
        val at = laid[pass].span.start + into
        val held = samples.toneAt(at, PRIMARY_HZ) / reference
        withClue("at $at the audio track read $held of the level it holds at $LOOP_VIDEO_REFERENCE") {
          (abs(held - 1f) <= ToneAnalysis.MEASURED_GAIN_TOLERANCE).shouldBeTrue()
        }
      }

      val (picturePass, pictureInto) = LoopingCases.VIDEO_READINGS.first()
      val pictureAt = laid[picturePass].span.start + pictureInto
      val fixtureSpread =
        fixture.frameAt(fixture.bed.absolutePath, LoopingCases.VIDEO_TRIM.start + pictureInto).spread()
      val spread = fixture.frameAt(output.absolutePath, pictureAt).spread()
      withClue(
        "the frame at $pictureAt spans $spread against the fixture's own $fixtureSpread, so it carries the fill",
      ) {
        (spread >= fixtureSpread * PICTURE_SPREAD_FLOOR).shouldBeTrue()
      }

      output.delete()
    }

  private fun assertRunsFor(
    plan: ExportPlan,
    written: MediaInfo,
  ) {
    val frame =
      1.seconds /
        withClue("the written file names no frame rate") {
          written.video?.frameRate.shouldNotBeNull()
        }.toDouble()
    withClue("the file runs for ${written.duration}, where the plan laid ${plan.duration} and a frame is $frame") {
      (abs((written.duration - plan.duration).inWholeMicroseconds) <= frame.inWholeMicroseconds).shouldBeTrue()
    }
  }

  private fun ResolvedTrack.assertLaysPasses(
    lengths: List<Duration>,
    duration: Duration,
  ) {
    val expected =
      passesCovering(lengths, runLengthOf(looping, start, lengths, duration)).map { pass ->
        Triple(pass.index, start + pass.offset, start + pass.offset + pass.length)
      }
    clips.map { Triple(it.sourceIndex, it.span.start, it.span.endExclusive) } shouldBe expected
  }

  private fun assertFadeCarriesAcross(laid: List<ResolvedClip>) {
    laid.zipWithNext { earlier, later ->
      val closed = earlier.gain.gainAt(earlier.outputDuration)
      val opened = later.gain.gainAt(Duration.ZERO)
      withClue("a pass opened at $opened where the one before it closed at $closed, so the fade restarted") {
        (abs(opened - closed) <= ResolvedGain.PRODUCT_TOLERANCE).shouldBeTrue()
      }
    }
  }

  private fun fixtureRatio(): Float =
    decodedAudio(fixture.bed.absolutePath).toneAt(FIXTURE_READING, BED_HZ) /
      decodedAudio(fixture.long.absolutePath).toneAt(FIXTURE_READING, PRIMARY_HZ)

  private fun assertBedLevel(
    samples: FloatArray,
    fixtures: Float,
    clip: ResolvedClip,
    against: ResolvedGain,
    into: Duration,
    what: String,
  ) {
    withClue(
      "$into runs past $what, which is ${clip.outputDuration} long",
    ) { (into < clip.outputDuration).shouldBeTrue() }
    val level = withClue("$what is read against a track whose own gain ramps") { against.constant.shouldNotBeNull() }
    val at = clip.span.start + into
    val expected = fixtures * (clip.gain.gainAt(into) / level)
    val measured = samples.bedAgainstPrimary(at)
    withClue("at $at, $into into $what, the bed read $measured against $expected from the laid gain") {
      (abs(measured - expected) <= ToneAnalysis.MEASURED_GAIN_TOLERANCE).shouldBeTrue()
    }
  }

  private fun FloatArray.bedAgainstPrimary(at: Duration): Float = toneAt(at, BED_HZ) / toneAt(at, PRIMARY_HZ)

  private fun ByteArray.spread(): Int {
    var low = Int.MAX_VALUE
    var high = Int.MIN_VALUE
    for (byte in this) {
      val value = byte.toInt() and 0xFF
      if (value < low) low = value
      if (value > high) high = value
    }
    return high - low
  }

  private companion object {
    val MIXED_READING = 5_500.milliseconds

    val LOOP_VIDEO_REFERENCE = 500.milliseconds

    const val AAC_FRAME_SAMPLES = 1024

    const val PICTURE_SPREAD_FLOOR = 0.5f
  }
}
