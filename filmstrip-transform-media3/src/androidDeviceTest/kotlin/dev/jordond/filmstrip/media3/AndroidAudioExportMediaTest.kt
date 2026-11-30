package dev.jordond.filmstrip.media3

import dev.jordond.filmstrip.edit.AudioLevel
import dev.jordond.filmstrip.edit.AudioSpec
import dev.jordond.filmstrip.edit.Clip
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.TimeRange
import dev.jordond.filmstrip.edit.Track
import dev.jordond.filmstrip.edit.TrackContent
import dev.jordond.filmstrip.edit.compositionOf
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.export.ExportStatus
import dev.jordond.filmstrip.media.MediaSink
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.media3.Media3ExportProbe.Companion.CLIP
import dev.jordond.filmstrip.media3.Media3ExportProbe.Companion.TIMEOUT
import dev.jordond.filmstrip.test.LoopingCases
import dev.jordond.filmstrip.test.ToneAnalysis.MEASURED_GAIN_TOLERANCE
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedClip
import io.kotest.assertions.withClue
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.test.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/**
 * Exports read back for their sound: which tracks are written, and a bed mixed under the primary at the gain
 * the plan folded.
 */
class AndroidAudioExportMediaTest : AndroidExportCase() {
  @Test
  fun removingAudioWritesNoAudioTrack() =
    runTest(timeout = TIMEOUT) {
      val source = probe.fixture(CLIP)
      val silent = composition(source).withAudio(AudioSpec.Remove)

      val written = export(probe.plan(silent, ExportSpec(heightPx = 240)))

      withClue("AudioSpec.Remove must not leave an audio track behind") { written.audio.shouldBeNull() }
    }

  // The whole point of AudioSpec.AudioOnly is a file with no video track, so an assertion that
  // only checked the audio survived would pass even if a full video track were written alongside
  // it.
  @Test
  fun audioOnlyWritesAnAudioTrackAndNoVideoTrack() =
    runTest(timeout = TIMEOUT) {
      val source = probe.fixture(CLIP)
      val audioOnly = composition(source).withAudio(AudioSpec.AudioOnly)

      val plan = probe.plan(audioOnly, ExportSpec())
      val statuses = withContext(Dispatchers.Default) { probe.filmstrip.export(plan, MediaSink.temporary()).toList() }

      withClue("the first status is always Started") { (statuses.first() is ExportStatus.Started) shouldBe true }
      val finished = statuses.last()
      if (finished is ExportStatus.Failure) throw AssertionError("export failed: ${finished.error.message}")
      val success = finished.shouldBeInstanceOf<ExportStatus.Success>()

      // Read it back the way a caller would, without trusting what the encoder reported.
      val written = probe.infoOf(success.output.asSource())
      val audio = withClue("the written file has no audio track") { written.audio.shouldNotBeNull() }
      withClue("expected a sane sample rate, got ${audio.sampleRate}") { (audio.sampleRate > 0) shouldBe true }
      withClue("AudioSpec.AudioOnly must not leave a video track behind") { written.video.shouldBeNull() }
      written.duration shouldBeCloseTo 2_000.milliseconds
    }

  /**
   * A music bed mixed under the primary, read back out of the file the encoder wrote.
   *
   * The two sources carry different tones, so a level measured in the output can be attributed to
   * one of them instead of to their sum. The bed opens late and its clip is trimmed short enough to
   * repeat inside the primary's two seconds, which is what puts a later pass under the middle of
   * the timeline where an offset that never applied and a loop that never repeated both show up.
   */
  @Test
  fun mixesALoopingBedUnderThePrimaryAtTheGainThePlanFolded() =
    runTest(timeout = TIMEOUT) {
      val primaryFile = probe.fixtureFile(CLIP)
      val bedFile = probe.fixtureFile(CLIP_BED)
      val spec = ExportSpec(heightPx = 240)
      val edit =
        Composition(
          listOf(
            Track(listOf(Clip(MediaSource.of(primaryFile.path)))),
            Track(
              clips = listOf(Clip(MediaSource.of(bedFile.path), trim = TimeRange.of(Duration.ZERO, BED_PASS))),
              content = TrackContent.Audio,
              audio = AudioLevel.Volume(BED_VOLUME),
              start = BED_START,
              looping = true,
            ),
          ),
        )

      val lowered = lowered(edit, spec)
      val primaryClip = lowered.tracks[0].clips.single()
      val laid = lowered.tracks[1].clips
      val tones = sourceTones(primaryFile, bedFile)

      val written = decodeAudio(probe.export(probe.plan(edit, spec)))

      withClue("the decode ran out at ${written.duration}, before the window this measures") {
        (written.duration >= MIDDLE_AT + WINDOW) shouldBe true
      }

      // Before the bed opens the plan has it silent, which is what a track that ignored its start
      // breaks.
      val early = EARLY_AT + WINDOW / 2
      val beforeStart = written.bedGainAt(early, WINDOW, tones, primaryClip.gain.gainAt(early))
      withClue("the bed plays at $beforeStart before it starts, so the start never applied") {
        (beforeStart <= MEASURED_GAIN_TOLERANCE) shouldBe true
      }

      // The middle of the timeline, inside a pass the bed only reaches by repeating. The planner
      // holds one clip per pass, so which pass covers the reading and how far into it the reading
      // sits both come off the laid list instead of being worked out from the fixture's length.
      val middle = MIDDLE_AT + WINDOW / 2
      val pass = laid.passCovering(middle)
      val measured = written.bedGainAt(middle, WINDOW, tones, primaryClip.gain.gainAt(middle))
      val expected = laid[pass].gain.gainAt(middle - laid[pass].span.start)
      withClue("$middle lands in pass ${pass + 1} of ${laid.size}, so nothing here is past the bed's own end") {
        (pass >= 1) shouldBe true
      }
      withClue("the bed plays at $measured a loop pass past its own end, where the plan folded $expected") {
        (abs(measured - expected) <= MEASURED_GAIN_TOLERANCE) shouldBe true
      }
    }

  /**
   * A fade on the bed, read off the written file at points across the ramp rather than at its ends.
   *
   * Written through the DSL, with every reading inside the bed's first pass, so what is measured is
   * the ramp itself rather than what a repeat does with it. Each point is compared against the curve
   * the planner folded at the same instant. A midpoint on its own would not be enough, since a
   * symmetric ramp reads the same at its centre whichever way it runs.
   */
  @Test
  fun fadesTheBedInAlongTheCurveThePlanFolded() =
    runTest(timeout = TIMEOUT) {
      val primaryFile = probe.fixtureFile(CLIP)
      val bedFile = probe.fixtureFile(CLIP_BED)
      val spec = ExportSpec(heightPx = 240)
      val edit =
        compositionOf {
          clip(MediaSource.of(primaryFile.path))
          track(TrackContent.Audio) {
            clip(MediaSource.of(bedFile.path)) { trim(Duration.ZERO, FADE_PASS) }
            fadeIn(FADE_LENGTH)
            startAt(BED_START)
            looping()
          }
        }

      val lowered = lowered(edit, spec)
      val primaryClip = lowered.tracks[0].clips.single()
      val bedClip = lowered.tracks[1].clips.first()
      val tones = sourceTones(primaryFile, bedFile)

      val written = decodeAudio(probe.export(probe.plan(edit, spec)))

      withClue("the decode ran out at ${written.duration}, before the ramp this measures") {
        (written.duration >= BED_START + RAMP_AT.last() + RAMP_WINDOW) shouldBe true
      }

      val firstPassEnds = bedClip.span.start + bedClip.outputDuration
      RAMP_AT.forEach { inClip ->
        val at = bedClip.span.start + inClip
        withClue("$at reads past the first pass, which ends at $firstPassEnds") { (at < firstPassEnds) shouldBe true }
        val measured = written.bedGainAt(at, RAMP_WINDOW, tones, primaryClip.gain.gainAt(at))
        val expected = bedClip.gain.gainAt(inClip)
        withClue("the bed plays at $measured $inClip into its pass, where the plan folded $expected") {
          (abs(measured - expected) <= MEASURED_GAIN_TOLERANCE) shouldBe true
        }
      }
    }

  /**
   * Every pass of a trimmed, offset bed, read out of the written file against the gain the planner
   * laid for that pass.
   *
   * The track's fade runs once over the whole run rather than restarting each pass, so pass two
   * opens well above zero and the ramp is read at a quarter and at three quarters of its length
   * instead of only at its middle. The last pass is cut where the composition ends, and a backend
   * that laid a whole pass there runs long.
   */
  @Test
  fun measuresEveryPassOfALoopingBedAgainstTheLaidGain() =
    runTest(timeout = TIMEOUT) {
      val primaryFile = probe.fixtureFile(CLIP_LONG)
      val bedFile = probe.fixtureFile(CLIP_BED)
      val spec = ExportSpec(heightPx = 240)
      val edit =
        compositionOf {
          clip(MediaSource.of(primaryFile.path)) { trim(Duration.ZERO, LoopingCases.PRIMARY_RUN) }
          track(TrackContent.Audio) {
            clip(MediaSource.of(bedFile.path)) { trim(LoopingCases.BED_TRIM) }
            fadeIn(LoopingCases.TRACK_FADE)
            startAt(LoopingCases.BED_START)
            looping()
          }
        }

      val lowered = lowered(edit, spec)
      val primaryClip = lowered.tracks[0].clips.single()
      val laid = lowered.tracks[1].clips
      lowered.tracks[1].pinSchedule(LoopingCases.BED_LENGTHS, lowered.duration)
      // Without this the whole case reads zero against zero and passes while the fade replays.
      withClue(
        "pass two opens at ${laid[1].gain.gainAt(Duration.ZERO)}, so the track fade restarted rather than carried on",
      ) {
        (laid[1].gain.gainAt(Duration.ZERO) > MEASURED_GAIN_TOLERANCE) shouldBe true
      }
      val tones = sourceTones(primaryFile, bedFile)

      val plan = probe.plan(edit, spec)
      val file = probe.export(plan)
      val written = decodeAudio(file)

      val before = LoopingCases.BEFORE_BED
      val quiet = written.bedGainAt(before, LOOP_WINDOW, tones, primaryClip.gain.gainAt(before))
      withClue("the bed plays at $quiet at $before, before it starts") {
        (quiet <= MEASURED_GAIN_TOLERANCE) shouldBe true
      }

      LoopingCases.BED_READINGS.forEach { written.readBed(laid, it, tones, primaryClip) }

      assertRunsFor(probe.infoOf(MediaSource.of(file.path)), written, tones, plan)
    }

  /**
   * A looping track of two clips, told apart in the mix by the volume the second one carries.
   *
   * Both clips carry the same tone, so what separates them is the level, and reading each of them a
   * pass or more past the first is what catches a track that went silent after pass one. The reading
   * inside the quieter clip is also held below the louder one, since a lowering that played both
   * clips of a pass over each other reads their sum there.
   */
  @Test
  fun tellsTwoLoopingBedClipsApartByTheVolumeTheyCarry() =
    runTest(timeout = TIMEOUT) {
      val primaryFile = probe.fixtureFile(CLIP_LONG)
      val bedFile = probe.fixtureFile(CLIP_BED)
      val spec = ExportSpec(heightPx = 240)
      val edit =
        compositionOf {
          clip(MediaSource.of(primaryFile.path)) { trim(Duration.ZERO, LoopingCases.PRIMARY_RUN) }
          track(TrackContent.Audio) {
            clip(MediaSource.of(bedFile.path)) {
              trim(LoopingCases.LOUD_TRIM)
              audio(AudioLevel.Inherit)
            }
            clip(MediaSource.of(bedFile.path)) {
              trim(LoopingCases.QUIET_TRIM)
              audio(AudioLevel.Volume(LoopingCases.QUIET_VOLUME))
            }
            startAt(LoopingCases.PAIR_START)
            looping()
          }
        }

      val lowered = lowered(edit, spec)
      val primaryClip = lowered.tracks[0].clips.single()
      val laid = lowered.tracks[1].clips
      lowered.tracks[1].pinSchedule(LoopingCases.PAIR_LENGTHS, lowered.duration)
      val tones = sourceTones(primaryFile, bedFile)

      val plan = probe.plan(edit, spec)
      val file = probe.export(plan)
      val written = decodeAudio(file)

      val levels = LoopingCases.PAIR_READINGS.map { written.readBed(laid, it, tones, primaryClip) }
      val (loud, quiet) = levels

      withClue("the bed read $loud a pass past its first, so it went silent") {
        (loud > MEASURED_GAIN_TOLERANCE) shouldBe true
      }
      withClue("the quiet clip read $quiet against the loud clip's $loud, so the two play over each other") {
        (quiet < loud - MEASURED_GAIN_TOLERANCE) shouldBe true
      }

      assertRunsFor(probe.infoOf(MediaSource.of(file.path)), written, tones, plan)
    }

  /**
   * Which laid pass covers [at].
   */
  private fun List<ResolvedClip>.passCovering(at: Duration): Int {
    val index = indexOfLast { it.span.start <= at }
    withClue("$at sits before the first of $size laid passes") { (index >= 0) shouldBe true }
    val clip = this[index]
    withClue("$at falls in the gap after pass ${index + 1}, which ends at ${clip.span.start + clip.outputDuration}") {
      (at < clip.span.start + clip.outputDuration) shouldBe true
    }
    return index
  }

  private companion object {
    const val BED_VOLUME = 0.5f

    // The bed's clip, and the gap in front of it. Different lengths on purpose. A pass has to open
    // every BED_PASS once the bed has started, the way it does on the other three backends, and a
    // reading that counted the gap into the period would open one every BED_START + BED_PASS and
    // leave silence between. Equal lengths hide that, since a pass lands under MIDDLE_AT either way.
    val BED_START = 600.milliseconds
    val BED_PASS = 400.milliseconds

    // The fade test's own bed, whose pass is longer than the loop test's so the ramp has room to be
    // read across its range, with a stretch past the ramp's top to read the plateau on.
    val FADE_PASS = 1_200.milliseconds
    val FADE_LENGTH = 800.milliseconds

    // Where the ramp is read, in the bed clip's own time. Three points across it and one past its
    // top, which is what says the ramp stopped at the peak instead of climbing through it. Every
    // window sits 150ms clear of the stretch it measures.
    val RAMP_AT = listOf(200.milliseconds, 400.milliseconds, 600.milliseconds, 1_000.milliseconds)

    // Short enough to sit inside the stretch it measures, and a whole number of cycles of both
    // tones, so neither leaks into the other's reading.
    val RAMP_WINDOW = 100.milliseconds
  }
}
