package dev.jordond.filmstrip.ffmpeg

import dev.jordond.filmstrip.ExperimentalFilmstripApi
import dev.jordond.filmstrip.color.ArgbColor
import dev.jordond.filmstrip.edit.AudioCrossfade
import dev.jordond.filmstrip.edit.AudioLevel
import dev.jordond.filmstrip.edit.AudioSpec
import dev.jordond.filmstrip.edit.Clip
import dev.jordond.filmstrip.edit.ClipSpeed
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.EnvelopePoint
import dev.jordond.filmstrip.edit.SpeedPoint
import dev.jordond.filmstrip.edit.Track
import dev.jordond.filmstrip.edit.TrackContent
import dev.jordond.filmstrip.edit.Transition
import dev.jordond.filmstrip.edit.TransitionKind
import dev.jordond.filmstrip.edit.compositionOf
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.export.ExportStatus
import dev.jordond.filmstrip.ffmpeg.internal.lowering.RAMP_FRAME_SAMPLES
import dev.jordond.filmstrip.ffmpeg.support.CrossfadeRead
import dev.jordond.filmstrip.ffmpeg.support.ExportConstants.BED_GAIN
import dev.jordond.filmstrip.ffmpeg.support.ExportConstants.BED_HZ
import dev.jordond.filmstrip.ffmpeg.support.ExportConstants.BED_START
import dev.jordond.filmstrip.ffmpeg.support.ExportConstants.FIXTURE_READING
import dev.jordond.filmstrip.ffmpeg.support.ExportConstants.PRIMARY_HZ
import dev.jordond.filmstrip.ffmpeg.support.ExportConstants.QUIET_READING
import dev.jordond.filmstrip.ffmpeg.support.ExportConstants.TIMEOUT
import dev.jordond.filmstrip.ffmpeg.support.FfmpegExportFixture
import dev.jordond.filmstrip.ffmpeg.support.crossfadeRead
import dev.jordond.filmstrip.ffmpeg.support.decodedAudio
import dev.jordond.filmstrip.ffmpeg.support.flatClip
import dev.jordond.filmstrip.ffmpeg.support.hostFfprobe
import dev.jordond.filmstrip.ffmpeg.support.levelAt
import dev.jordond.filmstrip.ffmpeg.support.noiseSource
import dev.jordond.filmstrip.ffmpeg.support.onlyClip
import dev.jordond.filmstrip.ffmpeg.support.samplesOf
import dev.jordond.filmstrip.ffmpeg.support.stepAt
import dev.jordond.filmstrip.ffmpeg.support.toneAt
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.media.MediaSink
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.media.ProbeResult
import dev.jordond.filmstrip.test.ToneAnalysis
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedClip
import dev.jordond.filmstrip.transform.internal.resolve.TransitionPartner
import dev.jordond.filmstrip.transform.internal.resolve.curveOver
import io.kotest.assertions.withClue
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.nulls.shouldBeNull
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

@OptIn(ExperimentalFilmstripApi::class)
class FfmpegAudioMediaTest {
  private val fixture = FfmpegExportFixture()

  @Test
  fun `exports audio only with no video track`() =
    runTest(timeout = TIMEOUT) {
      if (!fixture.available()) return@runTest

      val output = File.createTempFile("filmstrip-audio-only", ".mp4").also { it.delete() }
      val composition =
        compositionOf {
          clip(MediaSource.ofPath(fixture.landscape.absolutePath))
          audio(AudioSpec.AudioOnly)
        }

      val finished =
        fixture.filmstrip
          .export(composition, ExportSpec(), MediaSink.ofPath(output.absolutePath))
          .toList()
          .last()
      if (finished is ExportStatus.Failure) error(finished.error.message)

      val success = finished.shouldBeInstanceOf<ExportStatus.Success>()
      success.info.video.shouldBeNull()
      success.info.audio
        .shouldNotBeNull()
        .sampleRate shouldBe 48_000
      withClue("duration was ${success.info.duration}") {
        (success.info.duration in 1_800.milliseconds..2_300.milliseconds).shouldBeTrue()
      }

      streamTypes(output.absolutePath) shouldBe listOf("audio")

      output.delete()
    }

  @Test
  fun `ramps a clip fade along the curve the plan resolved`() =
    runTest(timeout = TIMEOUT) {
      if (!fixture.available()) return@runTest

      assertRamps(AudioLevel.Envelope(listOf(EnvelopePoint(Duration.ZERO, 0f), EnvelopePoint(FADE, 1f))))
    }

  @Test
  fun `ramps a curve too long for one volume node along the same curve`() =
    runTest(timeout = TIMEOUT) {
      if (!fixture.available()) return@runTest

      val points = (0..CHAINED_POINTS).map { EnvelopePoint(RAMP_STEP * it, it.toFloat() / CHAINED_POINTS) }
      assertRamps(AudioLevel.Envelope(points))
    }

  private suspend fun assertRamps(level: AudioLevel) {
    val source = MediaSource.ofPath(fixture.landscape.absolutePath)
    val length =
      fixture.filmstrip
        .probe(source)
        .shouldBeInstanceOf<ProbeResult.Success>()
        .info.duration
    val output = File.createTempFile("filmstrip-ramp", ".mp4").also { it.delete() }
    val composition = compositionOf { clip(source) { audio(level) } }

    val finished =
      fixture.filmstrip
        .export(composition, ExportSpec(), MediaSink.ofPath(output.absolutePath))
        .toList()
        .last()
    if (finished is ExportStatus.Failure) error(finished.error.message)
    finished.shouldBeInstanceOf<ExportStatus.Success>()

    val curve = level.curveOver(length)
    val samples = decodedAudio(output.absolutePath)
    val reference = samples.levelAt(REFERENCE_AT) / curve.gainAt(REFERENCE_AT)

    RAMP_READINGS.forEach { at ->
      val expected = curve.gainAt(at)
      val measured = samples.levelAt(at) / reference
      withClue("at $at the ramp read $measured against $expected from the resolved curve") {
        (abs(measured - expected) <= ENVELOPE_DRIFT).shouldBeTrue()
      }
    }

    output.delete()
  }

  @Test
  fun `ramps a bed in and out along the fades the plan folded`() =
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
            fadeIn(BED_FADE_IN)
            fadeOut(BED_FADE_OUT)
          }
        }
      val spec = ExportSpec(heightPx = 240)

      val output = File.createTempFile("filmstrip-fade", ".mp4").also { it.delete() }
      val finished =
        fixture.filmstrip
          .export(composition, spec, MediaSink.ofPath(output.absolutePath))
          .toList()
          .last()
      if (finished is ExportStatus.Failure) error(finished.error.message)
      finished.shouldBeInstanceOf<ExportStatus.Success>()

      val tracks = fixture.plannedTracks(composition, spec, listOf(primarySource, bedSource))
      val primaryGain = tracks.first().onlyClip.gain
      val bedGain = tracks.last().onlyClip.gain
      withClue("the folded bed gain never ramps, so there is no fade to read") { bedGain.constant.shouldBeNull() }

      val bedLength = bedGain.end - bedGain.start
      val readings =
        listOf(
          BED_FADE_IN * 0.25,
          BED_FADE_IN * 0.75,
          (BED_FADE_IN + bedLength - BED_FADE_OUT) / 2,
          bedLength - BED_FADE_OUT * 0.75,
          bedLength - BED_FADE_OUT * 0.25,
        )

      val written = decodedAudio(output.absolutePath)
      val bedTone = decodedAudio(fixture.bed.absolutePath).toneAt(FIXTURE_READING, BED_HZ)
      val primaryTone = decodedAudio(fixture.long.absolutePath).toneAt(FIXTURE_READING, PRIMARY_HZ)

      readings.forEach { withinBed ->
        val at = BED_START + withinBed
        val expected =
          (bedTone / primaryTone) * (bedGain.gainAt(withinBed) / primaryGain.gainAt(at))
        val measured = written.toneAt(at, BED_HZ) / written.toneAt(at, PRIMARY_HZ)
        withClue("at $withinBed into the bed it read $measured against $expected from the folded curve") {
          (abs(measured - expected) <= ToneAnalysis.MEASURED_GAIN_TOLERANCE).shouldBeTrue()
        }
      }

      val before = written.toneAt(QUIET_READING, BED_HZ) / written.toneAt(QUIET_READING, PRIMARY_HZ)
      withClue("the bed read $before at $QUIET_READING, before it starts") {
        (before <= ToneAnalysis.MEASURED_GAIN_TOLERANCE).shouldBeTrue()
      }

      output.delete()
    }

  @Test
  fun `a crossfade sums the two clips in power at the levels their gains resolved`() =
    runTest(timeout = TIMEOUT) {
      if (!fixture.available()) return@runTest

      val outgoing = noiseSource(seed = 1, amplitude = 0.5, length = CLIP)
      val incoming = noiseSource(seed = 2, amplitude = 0.4, length = CLIP)
      val composition =
        compositionOf {
          clip(outgoing.source)
          clip(incoming.source) { transitionIn(TransitionKind.Dissolve, WINDOW) }
        }

      val read = fixture.crossfadeRead(composition, listOf(outgoing, incoming))

      read.samples.size.toLong() shouldBe samplesOf(read.track.duration)
      read.assertCrossfade(read.track.clips[0], read.track.clips[1])
    }

  @Test
  fun `a crossfade keeps its length and levels with a speed ramped clip on one side`() =
    runTest(timeout = TIMEOUT) {
      if (!fixture.available()) return@runTest

      val outgoing = noiseSource(seed = 3, amplitude = 0.5, length = CLIP)
      val ramped = noiseSource(seed = 4, amplitude = 0.4, length = CLIP)
      val ramp = ClipSpeed.Ramp(listOf(SpeedPoint(Duration.ZERO, 2.0), SpeedPoint(CLIP, 1.0)))
      val composition =
        compositionOf {
          clip(outgoing.source)
          clip(ramped.source) {
            speed(ramp)
            transitionIn(TransitionKind.Dissolve, WINDOW)
          }
        }

      val read = fixture.crossfadeRead(composition, listOf(outgoing, ramped))

      read.samples.size.toLong() shouldBe samplesOf(read.track.duration)
      read.assertCrossfade(read.track.clips[0], read.track.clips[1])
    }

  @Test
  fun `a cut crossfade plays the outgoing clip alone then the incoming clip alone with the step at the middle`() =
    runTest(timeout = TIMEOUT) {
      if (!fixture.available()) return@runTest

      val outgoing = noiseSource(seed = 5, amplitude = 0.5, length = CLIP)
      val incoming = noiseSource(seed = 6, amplitude = 0.15, length = CLIP)
      val cut = Transition(TransitionKind.Dissolve, WINDOW, audio = AudioCrossfade.Cut)
      val composition =
        compositionOf {
          clip(outgoing.source)
          clip(incoming.source) { transitionIn(cut) }
        }

      val read = fixture.crossfadeRead(composition, listOf(outgoing, incoming))
      val (first, second) = read.track.clips
      val window = checkNotNull(second.transitionIn).window
      val length = checkNotNull(window.duration)

      read.samples.size.toLong() shouldBe samplesOf(read.track.duration)
      val quarter = window.start + length * QUARTER
      val threeQuarters = window.start + length * THREE_QUARTERS
      read.gainOf(second, quarter) shouldBe 0f
      read.gainOf(first, threeQuarters) shouldBe 0f
      read.assertLevel(read.gainOf(first, quarter) * read.levelOf(first), quarter)
      read.assertLevel(read.gainOf(second, threeQuarters) * read.levelOf(second), threeQuarters)

      val middle = samplesOf(window.start + length / 2).toInt()
      val step = read.samples.stepAt(middle - STEP_SEARCH, middle + STEP_SEARCH)
      withClue("the step sat at sample $step against the window's middle at $middle") {
        (abs(step - middle) <= RAMP_FRAME_SAMPLES).shouldBeTrue()
      }
    }

  @Test
  fun `every pass of a looping audio track crossfades`() =
    runTest(timeout = TIMEOUT) {
      if (!fixture.available()) return@runTest

      val first = noiseSource(seed = 7, amplitude = 0.5, length = CLIP, withPicture = false)
      val second = noiseSource(seed = 8, amplitude = 0.4, length = CLIP, withPicture = false)
      val picture = MediaSource.ofPath(flatClip(GREY, LOOP_RUN, Size(160, 120), 10).absolutePath)
      val dissolve = Transition(TransitionKind.Dissolve, WINDOW)
      val composition =
        Composition(
          listOf(
            Track(listOf(Clip(picture))),
            Track(
              listOf(Clip(first.source), Clip(second.source, transitionIn = dissolve)),
              content = TrackContent.Audio,
              looping = true,
            ),
          ),
        )

      val read = fixture.crossfadeRead(composition, listOf(first, second), listOf(picture), trackIndex = 1)

      val clips = read.track.clips
      val windows = clips.withIndex().filter { (_, clip) -> clip.transitionIn?.partner is TransitionPartner.Clip }
      withClue("the looping track laid ${clips.size} clips") { (windows.size >= 2).shouldBeTrue() }
      windows.forEach { (index, clip) -> read.assertCrossfade(clips[index - 1], clip) }
    }

  @Test
  fun `a crossfade between two audio only clips sums them at the levels their gains resolved`() =
    runTest(timeout = TIMEOUT) {
      if (!fixture.available()) return@runTest

      val outgoing = noiseSource(seed = 9, amplitude = 0.5, length = CLIP, withPicture = false)
      val incoming = noiseSource(seed = 10, amplitude = 0.4, length = CLIP, withPicture = false)
      val picture = MediaSource.ofPath(flatClip(GREY, 5.seconds, Size(160, 120), 10).absolutePath)
      val composition =
        compositionOf {
          clip(picture)
          track(TrackContent.Audio) {
            clip(outgoing.source)
            clip(incoming.source) { transitionIn(TransitionKind.Dissolve, WINDOW) }
          }
        }

      val read = fixture.crossfadeRead(composition, listOf(outgoing, incoming), listOf(picture), trackIndex = 1)

      read.samples.size.toLong() shouldBe samplesOf(read.track.duration)
      read.assertCrossfade(read.track.clips[0], read.track.clips[1])
    }

  private fun CrossfadeRead.assertCrossfade(
    outgoing: ResolvedClip,
    incoming: ResolvedClip,
  ) {
    val window = checkNotNull(incoming.transitionIn).window
    val length = checkNotNull(window.duration)
    listOf(QUARTER, 0.5, THREE_QUARTERS).forEach { share ->
      val at = window.start + length * share
      assertLevel(powerSum(outgoing, incoming, at), at)
    }
  }

  private fun CrossfadeRead.assertLevel(
    expected: Float,
    at: Duration,
  ) {
    val measured = samples.levelAt(at)
    withClue("at $at the sound read $measured against $expected from the resolved gains") {
      (abs(measured - expected) <= expected * NOISE_DRIFT + QUIET_FLOOR).shouldBeTrue()
    }
  }

  private fun streamTypes(path: String): List<String> {
    val process =
      ProcessBuilder(
        hostFfprobe,
        "-v",
        "error",
        "-show_entries",
        "stream=codec_type",
        "-of",
        "csv=p=0",
        path,
      ).start()
    val output = process.inputReader().readText()
    process.waitFor()
    return output.lineSequence().filter { it.isNotBlank() }.toList()
  }

  private companion object {
    val FADE = 1_000.milliseconds

    val RAMP_READINGS = listOf(250.milliseconds, 500.milliseconds, 750.milliseconds, FADE)

    val REFERENCE_AT = 1_500.milliseconds

    const val CHAINED_POINTS = 120
    val RAMP_STEP = 16.milliseconds

    const val ENVELOPE_DRIFT = 0.03f

    val CLIP = 3.seconds
    val GREY = ArgbColor(0xFF808080.toInt())
    val WINDOW = 1.seconds
    val LOOP_RUN = 8.seconds
    const val QUARTER = 0.25
    const val THREE_QUARTERS = 0.75
    const val NOISE_DRIFT = 0.1f
    const val QUIET_FLOOR = 0.003f
    const val STEP_SEARCH = 4_800

    val BED_FADE_IN = 1_200.milliseconds
    val BED_FADE_OUT = 900.milliseconds
  }
}
