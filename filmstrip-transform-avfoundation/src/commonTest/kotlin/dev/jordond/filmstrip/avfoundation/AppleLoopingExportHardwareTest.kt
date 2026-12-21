package dev.jordond.filmstrip.avfoundation

import dev.jordond.filmstrip.edit.AudioLevel
import dev.jordond.filmstrip.edit.TimeRange
import dev.jordond.filmstrip.edit.TrackContent
import dev.jordond.filmstrip.edit.compositionOf
import dev.jordond.filmstrip.effects.overlay.fade
import dev.jordond.filmstrip.export.ExportSpec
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
import io.kotest.matchers.shouldBe
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlin.math.abs
import kotlin.test.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds

@OptIn(ExperimentalForeignApi::class)
class AppleLoopingExportHardwareTest : AppleExportCase() {
  @Test
  fun `mixes a looping bed under the primary at the gain the plan folded`() =
    runTest(timeout = TIMEOUT) {
      val landscape = fixture("apple_export_a.mp4")
      val bed = fixture("tone_bed_880.mp4")

      val composition =
        compositionOf {
          clip(MediaSource.ofPath(landscape))
          track(TrackContent.Audio) {
            clip(MediaSource.ofPath(bed)) { trim(Duration.ZERO, BED_PASS) }
            audio(AudioLevel.Volume(BED_VOLUME))
            start(BED_START)
            looping()
          }
        }

      val spec = ExportSpec(heightPx = 240)
      val resolved = resolved(composition, spec)
      val bedTrack = resolved.tracks.single { it.content == TrackContent.Audio }
      val primaryTrack = resolved.tracks.single { it.content != TrackContent.Audio }
      val primaryClip = primaryTrack.clips.single()

      val middle = LOOPED + WINDOW / 2
      val pass = bedTrack.clips.indexOfLast { it.span.start <= middle }
      withClue("the window at $middle sits in pass ${pass + 1}, which the loop never had to lay down") {
        (pass >= 1).shouldBeTrue()
      }
      val bedClip = bedTrack.clips[pass]

      val output = temporaryPath("audio-bed")
      filmstrip.exportOrFail(composition, spec, output)
      val audio = audioOf(output)

      val primaryTone = audio.toneOver(LOOPED, WINDOW, PRIMARY_HZ)
      val bedTone = audio.toneOver(LOOPED, WINDOW, BED_HZ)
      val beforePrimary = audio.toneOver(BEFORE_BED, WINDOW, PRIMARY_HZ)
      val beforeBed = audio.toneOver(BEFORE_BED, WINDOW, BED_HZ)
      println("440Hz: $beforePrimary before the bed, $primaryTone inside pass ${pass + 1}")
      println("880Hz: $beforeBed before the bed, $bedTone inside pass ${pass + 1}")

      withClue("the primary's own tone never reached the file, reading $primaryTone") {
        (primaryTone > AUDIBLE).shouldBeTrue()
      }
      withClue("the window before the bed carries no primary, reading $beforePrimary") {
        (beforePrimary > AUDIBLE).shouldBeTrue()
      }
      withClue("the bed was audible at $beforeBed before its $BED_START start, against $bedTone once it had opened") {
        (beforeBed < bedTone * SILENT).shouldBeTrue()
      }

      val expected = bedClip.gain.gainAt(middle - bedClip.span.start) / primaryClip.gain.gainAt(middle)
      val measured = bedTone / primaryTone
      withClue("expected the bed at $expected of the primary, measured $measured ($bedTone against $primaryTone)") {
        (abs(measured - expected) <= GAIN_TOLERANCE).shouldBeTrue()
      }

      remove(output)
    }

  @Test
  fun `measures every pass of a looping bed against the gain the plan laid`() =
    runTest(timeout = TIMEOUT) {
      val long = fixture("apple_export_long.mp4")
      val bed = fixture("tone_bed_880.mp4")

      val composition =
        compositionOf {
          clip(MediaSource.ofPath(long)) { trim(TimeRange.of(Duration.ZERO, LoopingCases.PRIMARY_RUN)) }
          track(TrackContent.Audio) {
            clip(MediaSource.ofPath(bed)) { trim(LoopingCases.BED_TRIM) }
            start(LoopingCases.BED_START)
            fadeIn(LoopingCases.TRACK_FADE)
            looping()
          }
        }
      val spec = ExportSpec(heightPx = 240)

      val resolved = resolved(composition, spec)
      val bedTrack = resolved.tracks.single { it.content == TrackContent.Audio }
      val laid = bedTrack.clips
      val primary =
        resolved.tracks
          .single { it.content != TrackContent.Audio }
          .clips
          .single()

      bedTrack.assertLaysPasses(LoopingCases.BED_LENGTHS, resolved.duration)
      assertFadeCarriesAcross(laid)

      val output = temporaryPath("loop-passes")
      assertRunsFor(loopExported(composition, spec, output), resolved.duration)

      val audio = audioOf(output)
      val fixtures = fixtureRatio(bed, long)
      LoopingCases.BED_READINGS.forEach { (pass, into) ->
        assertBedLevel(audio, fixtures, laid[pass], primary, into, "pass ${pass + 1}")
      }

      val quiet = LoopingCases.BEFORE_BED
      val before = audio.bedAgainstPrimary(quiet)
      withClue("the bed read $before at $quiet, before its ${laid.first().span.start} start") {
        (before <= ToneAnalysis.MEASURED_GAIN_TOLERANCE).shouldBeTrue()
      }

      remove(output)
    }

  @Test
  fun `keeps two looping clips apart at the levels the plan laid`() =
    runTest(timeout = TIMEOUT) {
      val long = fixture("apple_export_long.mp4")
      val bed = fixture("tone_bed_880.mp4")

      val composition =
        compositionOf {
          clip(MediaSource.ofPath(long)) { trim(TimeRange.of(Duration.ZERO, LoopingCases.PRIMARY_RUN)) }
          track(TrackContent.Audio) {
            clip(MediaSource.ofPath(bed)) { trim(LoopingCases.LOUD_TRIM) }
            clip(MediaSource.ofPath(bed)) {
              trim(LoopingCases.QUIET_TRIM)
              audio(AudioLevel.Volume(LoopingCases.QUIET_VOLUME))
            }
            start(LoopingCases.PAIR_START)
            looping()
          }
        }
      val spec = ExportSpec(heightPx = 240)

      val resolved = resolved(composition, spec)
      val bedTrack = resolved.tracks.single { it.content == TrackContent.Audio }
      val laid = bedTrack.clips
      val primary =
        resolved.tracks
          .single { it.content != TrackContent.Audio }
          .clips
          .single()
      bedTrack.assertLaysPasses(LoopingCases.PAIR_LENGTHS, resolved.duration)

      val output = temporaryPath("loop-two-clips")
      assertRunsFor(loopExported(composition, spec, output), resolved.duration)

      val audio = audioOf(output)
      val fixtures = fixtureRatio(bed, long)

      val (firstPass, firstInto) = LoopingCases.PAIR_READINGS.first()
      val present = audio.bedAgainstPrimary(laid[firstPass].span.start + firstInto)
      withClue("the bed read $present a pass past its own end, where it should still be playing") {
        (present > ToneAnalysis.MEASURED_GAIN_TOLERANCE).shouldBeTrue()
      }

      LoopingCases.PAIR_READINGS.forEach { (index, into) ->
        val clip = if (laid[index].sourceIndex == 0) "clip A" else "clip B"
        assertBedLevel(audio, fixtures, laid[index], primary, into, "pass ${index / 2 + 1}, $clip")
      }

      remove(output)
    }

  @Test
  fun `loops a video primary under a longer audio track`() =
    runTest(timeout = TIMEOUT) {
      val long = fixture("apple_export_long.mp4")
      val bed = fixture("tone_bed_880.mp4")

      val composition =
        compositionOf {
          track {
            clip(MediaSource.ofPath(bed)) { trim(LoopingCases.VIDEO_TRIM) }
            looping()
          }
          track(TrackContent.Audio) {
            clip(MediaSource.ofPath(long)) { trim(TimeRange.of(Duration.ZERO, LoopingCases.UNDERLAY_RUN)) }
          }
        }
      val spec = ExportSpec(heightPx = 240)

      val resolved = resolved(composition, spec)
      val videoTrack = resolved.tracks.single { it.content != TrackContent.Audio }
      val laid = videoTrack.clips
      val tone =
        resolved.tracks
          .single { it.content == TrackContent.Audio }
          .clips
          .single()
      videoTrack.assertLaysPasses(LoopingCases.VIDEO_LENGTHS, resolved.duration)

      val output = temporaryPath("loop-video")
      assertRunsFor(loopExported(composition, spec, output), resolved.duration)

      val audio = audioOf(output)
      val fixtures = fixtureRatio(bed, long)
      LoopingCases.VIDEO_READINGS.forEach { (pass, into) ->
        assertBedLevel(audio, fixtures, laid[pass], tone, into, "pass ${pass + 1}")
      }

      val reference = audio.toneAt(LOOP_VIDEO_REFERENCE, PRIMARY_HZ)
      LoopingCases.VIDEO_READINGS.forEach { (pass, into) ->
        val at = laid[pass].span.start + into
        val held = audio.toneAt(at, PRIMARY_HZ) / reference
        withClue("at $at the audio track read $held of the level it holds at $LOOP_VIDEO_REFERENCE") {
          (abs(held - 1f) <= ToneAnalysis.MEASURED_GAIN_TOLERANCE).shouldBeTrue()
        }
      }

      val (picturePass, pictureInto) = LoopingCases.VIDEO_READINGS.first()
      val pictureAt = laid[picturePass].span.start + pictureInto
      val fixtureSpread = spreadOf(frameOf(bed, LoopingCases.VIDEO_TRIM.start + pictureInto))
      val spread = spreadOf(frameOf(output, pictureAt))
      withClue(
        "the frame at $pictureAt spans $spread against the fixture's own $fixtureSpread, so it carries the fill",
      ) {
        (spread >= fixtureSpread * PICTURE_SPREAD_FLOOR).shouldBeTrue()
      }

      remove(output)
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

  private fun assertBedLevel(
    audio: AudioProbe,
    fixtures: Float,
    clip: ResolvedClip,
    against: ResolvedClip,
    into: Duration,
    what: String,
  ) {
    withClue(
      "$into runs past $what, which is ${clip.outputDuration} long",
    ) { (into < clip.outputDuration).shouldBeTrue() }
    val at = clip.span.start + into
    val expected = fixtures * (clip.gain.gainAt(into) / against.gain.gainAt(at - against.span.start))
    val measured = audio.bedAgainstPrimary(at)
    withClue("at $at, $into into $what, the bed read $measured against $expected from the laid gain") {
      (abs(measured - expected) <= ToneAnalysis.MEASURED_GAIN_TOLERANCE).shouldBeTrue()
    }
  }

  private fun fixtureRatio(
    bed: String,
    primary: String,
  ): Float = audioOf(bed).toneAt(FIXTURE_READING, BED_HZ) / audioOf(primary).toneAt(FIXTURE_READING, PRIMARY_HZ)

  private fun AudioProbe.bedAgainstPrimary(at: Duration): Float = toneAt(at, BED_HZ) / toneAt(at, PRIMARY_HZ)

  private fun AudioProbe.toneAt(
    at: Duration,
    frequencyHz: Int,
  ): Float = toneOver(at - TONE_WINDOW / 2, TONE_WINDOW, frequencyHz)

  private companion object {
    const val PRIMARY_HZ = 440
    const val BED_HZ = 880

    val BED_PASS = 500.milliseconds
    val BED_START = 500.milliseconds
    const val BED_VOLUME = 0.5f

    val WINDOW = 250.milliseconds
    val BEFORE_BED = 150.milliseconds
    val LOOPED = 1_100.milliseconds

    const val AUDIBLE = 0.02f
    const val SILENT = 0.15f
    const val GAIN_TOLERANCE = 0.05f

    val TONE_WINDOW = 100.milliseconds

    val FIXTURE_READING = 500.milliseconds

    val LOOP_VIDEO_REFERENCE = 500.milliseconds
  }
}
