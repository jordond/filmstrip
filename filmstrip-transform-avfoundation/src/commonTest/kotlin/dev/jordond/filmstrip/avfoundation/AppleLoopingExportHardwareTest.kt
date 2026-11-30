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

/**
 * Exports of looping tracks, held to the passes and gains the plan laid.
 *
 * Each case exports through the real encoder and reads levels or frames out of the written file.
 */
@OptIn(ExperimentalForeignApi::class)
class AppleLoopingExportHardwareTest : AppleExportCase() {
  /**
   * The mix, read back off a real exported file rather than off the graph that was handed to the
   * writer.
   *
   * The bed carries the one tone no other fixture does, so a level measured at 880 Hz belongs to it
   * and to nothing else. It is trimmed shorter than the composition and held off past zero, which is
   * what makes the offset and the loop separable: 880 Hz has to be absent before the bed opens, and
   * present again inside a pass the loop had to lay down to reach.
   *
   * Levels are compared as a ratio against the primary's own tone in the same window, so the
   * amplitude the fixtures were generated at and whatever AAC did to the output both divide out. An
   * absolute threshold would be pinning the fixture generator rather than the mix.
   */
  @Test
  fun `mixes a looping bed under the primary at the gain the plan folded`() =
    runTest(timeout = TIMEOUT) {
      val landscape = fixture("apple_export_a.mp4")
      val bed = fixture("tone_bed_880.mp4")

      val composition =
        compositionOf {
          clip(MediaSource.of(landscape))
          track(TrackContent.Audio) {
            clip(MediaSource.of(bed)) { trim(Duration.ZERO, BED_PASS) }
            audio(AudioLevel.Volume(BED_VOLUME))
            startAt(BED_START)
            looping()
          }
        }

      val spec = ExportSpec(heightPx = 240)
      val resolved = resolved(composition, spec)
      val bedTrack = resolved.tracks.single { it.content == TrackContent.Audio }
      val primaryTrack = resolved.tracks.single { it.content != TrackContent.Audio }
      val primaryClip = primaryTrack.clips.single()

      // The plan holds one clip per pass, so which pass the window's middle lands in is read off
      // the laid list rather than worked out from the bed's own length.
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

      // The gain the planner folded, read off the plan rather than typed here, and sampled in the
      // pass's own time at the point inside it the window's middle lands on.
      val expected = bedClip.gain.gainAt(middle - bedClip.span.start) / primaryClip.gain.gainAt(middle)
      val measured = bedTone / primaryTone
      withClue("expected the bed at $expected of the primary, measured $measured ($bedTone against $primaryTone)") {
        (abs(measured - expected) <= GAIN_TOLERANCE).shouldBeTrue()
      }

      remove(output)
    }

  /**
   * Every pass the plan laid, read back out of the written file rather than only the one instant
   * the test above reaches.
   *
   * The bed's trim, the track's offset and the composition's length divide into each other nowhere,
   * so the last pass is always cut and no reading sits near a pass boundary. The track's fade covers
   * the whole run instead of restarting each pass, and the readings a quarter and three quarters
   * along it are what separate the two: a fade replayed per pass opens pass two at silence where
   * this one opens well up the ramp.
   */
  @Test
  fun `measures every pass of a looping bed against the gain the plan laid`() =
    runTest(timeout = TIMEOUT) {
      val long = fixture("apple_export_long.mp4")
      val bed = fixture("tone_bed_880.mp4")

      val composition =
        compositionOf {
          clip(MediaSource.of(long)) { trim(TimeRange.of(Duration.ZERO, LoopingCases.PRIMARY_RUN)) }
          track(TrackContent.Audio) {
            clip(MediaSource.of(bed)) { trim(LoopingCases.BED_TRIM) }
            startAt(LoopingCases.BED_START)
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

      // Asserted before a sample is measured, so a schedule that laid the wrong passes fails by
      // name rather than as a level that missed.
      bedTrack.assertLaysPasses(LoopingCases.BED_LENGTHS, resolved.duration)
      assertFadeCarriesAcross(laid)

      val output = temporaryPath("loop-passes")
      assertRunsFor(loopExported(composition, spec, output), resolved.duration)

      val audio = audioOf(output)
      val fixtures = fixtureRatio(bed, long)
      LoopingCases.BED_READINGS.forEach { (pass, into) ->
        assertBedLevel(audio, fixtures, laid[pass], primary, into, "pass ${pass + 1}")
      }

      // Before the track opens the bed contributes nothing, held to the same tolerance every
      // reading against a folded gain is.
      val quiet = LoopingCases.BEFORE_BED
      val before = audio.bedAgainstPrimary(quiet)
      withClue("the bed read $before at $quiet, before its ${laid.first().span.start} start") {
        (before <= ToneAnalysis.MEASURED_GAIN_TOLERANCE).shouldBeTrue()
      }

      remove(output)
    }

  /**
   * Two clips on one looping track, told apart by a clip volume rather than by frequency, since
   * there is only one bed tone to go round.
   *
   * Every pass lays A then B, so a reading inside B says the writer kept the two in order and cut
   * the run where the plan did rather than laying each clip on a loop of its own.
   */
  @Test
  fun `keeps two looping clips apart at the levels the plan laid`() =
    runTest(timeout = TIMEOUT) {
      val long = fixture("apple_export_long.mp4")
      val bed = fixture("tone_bed_880.mp4")

      val composition =
        compositionOf {
          clip(MediaSource.of(long)) { trim(TimeRange.of(Duration.ZERO, LoopingCases.PRIMARY_RUN)) }
          track(TrackContent.Audio) {
            clip(MediaSource.of(bed)) { trim(LoopingCases.LOUD_TRIM) }
            clip(MediaSource.of(bed)) {
              trim(LoopingCases.QUIET_TRIM)
              audio(AudioLevel.Volume(LoopingCases.QUIET_VOLUME))
            }
            startAt(LoopingCases.PAIR_START)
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

      // A writer that stopped after the first pass leaves silence from here on, which the levels
      // below would report as a gain that missed rather than as a bed that never arrived.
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

  /**
   * A looping video primary under a longer audio-only track, the case where the loop has to carry
   * pictures as well as samples.
   *
   * Before the passes were laid the writer ran the primary once and left the fill from there on, so
   * the frame inside the third pass is as much of the assertion as the tone is.
   */
  @Test
  fun `loops a video primary under a longer audio track`() =
    runTest(timeout = TIMEOUT) {
      val long = fixture("apple_export_long.mp4")
      val bed = fixture("tone_bed_880.mp4")

      val composition =
        compositionOf {
          // Written as a track rather than as a primary clip, since only a track carries looping
          // and the builder promotes a leading track to the primary one.
          track {
            clip(MediaSource.of(bed)) { trim(LoopingCases.VIDEO_TRIM) }
            looping()
          }
          track(TrackContent.Audio) {
            clip(MediaSource.of(long)) { trim(TimeRange.of(Duration.ZERO, LoopingCases.UNDERLAY_RUN)) }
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

      // The audio-only track holds one level for the whole composition, so its own tone cannot move
      // across the readings. A track laid only as far as the primary's first pass reads nothing at
      // the later ones, which every ratio above would report as the loop being wrong instead.
      val reference = audio.toneAt(LOOP_VIDEO_REFERENCE, PRIMARY_HZ)
      LoopingCases.VIDEO_READINGS.forEach { (pass, into) ->
        val at = laid[pass].span.start + into
        val held = audio.toneAt(at, PRIMARY_HZ) / reference
        withClue("at $at the audio track read $held of the level it holds at $LOOP_VIDEO_REFERENCE") {
          (abs(held - 1f) <= ToneAnalysis.MEASURED_GAIN_TOLERANCE).shouldBeTrue()
        }
      }

      // The picture inside a later pass, which is the bed's own pattern rather than the flat color
      // a composition with nothing laid on it falls back to.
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

  /**
   * Pins every laid pass of this track by which clip of the track it plays and by the span it holds,
   * against the run [passesCovering] derives for [lengths] over a composition of [duration].
   *
   * Whether the track loops decides how much of that composition it covers, so a track laid down
   * once is held to its own clips rather than to the whole run.
   */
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

  /**
   * Asserts each of [laid] opens on the gain the pass before it closed on.
   *
   * This is the whole difference between a track fade measured over the run and one replayed every
   * pass, and it is read off the plan rather than out of the file because a fade that restarts is
   * already wrong before anything is encoded.
   */
  private fun assertFadeCarriesAcross(laid: List<ResolvedClip>) {
    laid.zipWithNext { earlier, later ->
      val closed = earlier.gain.gainAt(earlier.outputDuration)
      val opened = later.gain.gainAt(Duration.ZERO)
      withClue("a pass opened at $opened where the one before it closed at $closed, so the fade restarted") {
        (abs(opened - closed) <= ResolvedGain.PRODUCT_TOLERANCE).shouldBeTrue()
      }
    }
  }

  /**
   * Asserts the bed reads at [clip]'s laid gain [into] that clip, against the 440 Hz track's own
   * level at the same instant.
   *
   * Where on the composition clock that lands comes off the laid span rather than being written
   * out here, so the level measured and the gain sampled cannot drift apart. Either curve is
   * measured from zero at its own clip's start, so [against] is sampled at the instant less that
   * clip's own span start.
   */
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

  /**
   * How loud the bed fixture's tone is against the long fixture's, so how loud either was generated
   * divides out of every reading taken from the mix.
   */
  private fun fixtureRatio(
    bed: String,
    primary: String,
  ): Float = audioOf(bed).toneAt(FIXTURE_READING, BED_HZ) / audioOf(primary).toneAt(FIXTURE_READING, PRIMARY_HZ)

  /**
   * The 880 Hz tone measured against the 440 Hz one at the same instant.
   *
   * Every level is read as a ratio of the two because an AAC round trip attenuates the whole mix,
   * and an absolute reading would be pinning the codec rather than the gain.
   */
  private fun AudioProbe.bedAgainstPrimary(at: Duration): Float = toneAt(at, BED_HZ) / toneAt(at, PRIMARY_HZ)

  /**
   * How much of [frequencyHz] the file carries around [at].
   *
   * The window is centred on [at] rather than opened there, because a reading taken across a ramp
   * is the mean gain over the window and a linear ramp's mean sits at its middle. Anchoring the
   * window's start instead would read a fade high by half the window's own rise.
   */
  private fun AudioProbe.toneAt(
    at: Duration,
    frequencyHz: Int,
  ): Float = toneOver(at - TONE_WINDOW / 2, TONE_WINDOW, frequencyHz)

  private companion object {
    // The tones the fixtures were generated with. Only the bed carries 880Hz, which is what lets a
    // level measured in the mix be attributed to one source.
    const val PRIMARY_HZ = 440
    const val BED_HZ = 880

    // Shorter than the composition, so the bed has to be laid down more than once to cover it.
    val BED_PASS = 500.milliseconds
    val BED_START = 500.milliseconds
    const val BED_VOLUME = 0.5f

    // Long enough to hold hundreds of cycles of either tone, and clear of both ends of the pass it
    // sits in so an encoder's priming cannot drag a neighbouring stretch into the measurement.
    val WINDOW = 250.milliseconds
    val BEFORE_BED = 150.milliseconds
    val LOOPED = 1_100.milliseconds

    // A presence floor rather than a claim about any gain, which is what the ratio makes. Well
    // under the level the fixtures were generated at and well over what a silent stretch reads.
    const val AUDIBLE = 0.02f
    const val SILENT = 0.15f
    const val GAIN_TOLERANCE = 0.05f

    // A hundred milliseconds, eighty-eight cycles of the bed's tone. Long enough for the two
    // frequencies to separate cleanly and short enough to sit well inside one pass.
    val TONE_WINDOW = 100.milliseconds

    // Inside both fixtures, where each holds its own steady tone.
    val FIXTURE_READING = 500.milliseconds

    // Inside the first pass, where the audio track's level is read before the loop repeats.
    val LOOP_VIDEO_REFERENCE = 500.milliseconds
  }
}
