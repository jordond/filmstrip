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

class AndroidAudioExportMediaTest : AndroidExportCase() {
  @Test
  fun removingAudioWritesNoAudioTrack() =
    runTest(timeout = TIMEOUT) {
      val source = probe.fixture(CLIP)
      val silent = composition(source).withAudio(AudioSpec.Remove)

      val written = export(probe.plan(silent, ExportSpec(heightPx = 240)))

      withClue("AudioSpec.Remove must not leave an audio track behind") { written.audio.shouldBeNull() }
    }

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

      val written = probe.infoOf(success.output.asSource())
      val audio = withClue("the written file has no audio track") { written.audio.shouldNotBeNull() }
      withClue("expected a sane sample rate, got ${audio.sampleRate}") { (audio.sampleRate > 0) shouldBe true }
      withClue("AudioSpec.AudioOnly must not leave a video track behind") { written.video.shouldBeNull() }
      written.duration shouldBeCloseTo 2_000.milliseconds
    }

  @Test
  fun mixesALoopingBedUnderThePrimaryAtTheGainThePlanFolded() =
    runTest(timeout = TIMEOUT) {
      val primaryFile = probe.fixtureFile(CLIP)
      val bedFile = probe.fixtureFile(CLIP_BED)
      val spec = ExportSpec(heightPx = 240)
      val edit =
        Composition(
          listOf(
            Track(listOf(Clip(MediaSource.ofPath(primaryFile.path)))),
            Track(
              clips = listOf(Clip(MediaSource.ofPath(bedFile.path), trim = TimeRange.of(Duration.ZERO, BED_PASS))),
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

      val early = EARLY_AT + WINDOW / 2
      val beforeStart = written.bedGainAt(early, WINDOW, tones, primaryClip.gain.gainAt(early))
      withClue("the bed plays at $beforeStart before it starts, so the start never applied") {
        (beforeStart <= MEASURED_GAIN_TOLERANCE) shouldBe true
      }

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

  @Test
  fun fadesTheBedInAlongTheCurveThePlanFolded() =
    runTest(timeout = TIMEOUT) {
      val primaryFile = probe.fixtureFile(CLIP)
      val bedFile = probe.fixtureFile(CLIP_BED)
      val spec = ExportSpec(heightPx = 240)
      val edit =
        compositionOf {
          clip(MediaSource.ofPath(primaryFile.path))
          track(TrackContent.Audio) {
            clip(MediaSource.ofPath(bedFile.path)) { trim(Duration.ZERO, FADE_PASS) }
            fadeIn(FADE_LENGTH)
            start(BED_START)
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

  @Test
  fun measuresEveryPassOfALoopingBedAgainstTheLaidGain() =
    runTest(timeout = TIMEOUT) {
      val primaryFile = probe.fixtureFile(CLIP_LONG)
      val bedFile = probe.fixtureFile(CLIP_BED)
      val spec = ExportSpec(heightPx = 240)
      val edit =
        compositionOf {
          clip(MediaSource.ofPath(primaryFile.path)) { trim(Duration.ZERO, LoopingCases.PRIMARY_RUN) }
          track(TrackContent.Audio) {
            clip(MediaSource.ofPath(bedFile.path)) { trim(LoopingCases.BED_TRIM) }
            fadeIn(LoopingCases.TRACK_FADE)
            start(LoopingCases.BED_START)
            looping()
          }
        }

      val lowered = lowered(edit, spec)
      val primaryClip = lowered.tracks[0].clips.single()
      val laid = lowered.tracks[1].clips
      lowered.tracks[1].pinSchedule(LoopingCases.BED_LENGTHS, lowered.duration)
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

      assertRunsFor(probe.infoOf(MediaSource.ofPath(file.path)), written, tones, plan)
    }

  @Test
  fun tellsTwoLoopingBedClipsApartByTheVolumeTheyCarry() =
    runTest(timeout = TIMEOUT) {
      val primaryFile = probe.fixtureFile(CLIP_LONG)
      val bedFile = probe.fixtureFile(CLIP_BED)
      val spec = ExportSpec(heightPx = 240)
      val edit =
        compositionOf {
          clip(MediaSource.ofPath(primaryFile.path)) { trim(Duration.ZERO, LoopingCases.PRIMARY_RUN) }
          track(TrackContent.Audio) {
            clip(MediaSource.ofPath(bedFile.path)) {
              trim(LoopingCases.LOUD_TRIM)
              audio(AudioLevel.Inherit)
            }
            clip(MediaSource.ofPath(bedFile.path)) {
              trim(LoopingCases.QUIET_TRIM)
              audio(AudioLevel.Volume(LoopingCases.QUIET_VOLUME))
            }
            start(LoopingCases.PAIR_START)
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

      assertRunsFor(probe.infoOf(MediaSource.ofPath(file.path)), written, tones, plan)
    }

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

    val BED_START = 600.milliseconds
    val BED_PASS = 400.milliseconds

    val FADE_PASS = 1_200.milliseconds
    val FADE_LENGTH = 800.milliseconds

    val RAMP_AT = listOf(200.milliseconds, 400.milliseconds, 600.milliseconds, 1_000.milliseconds)

    val RAMP_WINDOW = 100.milliseconds
  }
}
