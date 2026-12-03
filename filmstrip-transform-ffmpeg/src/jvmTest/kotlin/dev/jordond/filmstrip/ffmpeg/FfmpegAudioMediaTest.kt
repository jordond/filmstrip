package dev.jordond.filmstrip.ffmpeg

import dev.jordond.filmstrip.edit.AudioLevel
import dev.jordond.filmstrip.edit.AudioSpec
import dev.jordond.filmstrip.edit.EnvelopePoint
import dev.jordond.filmstrip.edit.TrackContent
import dev.jordond.filmstrip.edit.compositionOf
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.export.ExportStatus
import dev.jordond.filmstrip.ffmpeg.support.ExportConstants.BED_GAIN
import dev.jordond.filmstrip.ffmpeg.support.ExportConstants.BED_HZ
import dev.jordond.filmstrip.ffmpeg.support.ExportConstants.BED_START
import dev.jordond.filmstrip.ffmpeg.support.ExportConstants.FIXTURE_READING
import dev.jordond.filmstrip.ffmpeg.support.ExportConstants.PRIMARY_HZ
import dev.jordond.filmstrip.ffmpeg.support.ExportConstants.QUIET_READING
import dev.jordond.filmstrip.ffmpeg.support.ExportConstants.TIMEOUT
import dev.jordond.filmstrip.ffmpeg.support.FfmpegExportFixture
import dev.jordond.filmstrip.ffmpeg.support.decodedAudio
import dev.jordond.filmstrip.ffmpeg.support.hostFfprobe
import dev.jordond.filmstrip.ffmpeg.support.levelAt
import dev.jordond.filmstrip.ffmpeg.support.onlyClip
import dev.jordond.filmstrip.ffmpeg.support.toneAt
import dev.jordond.filmstrip.media.MediaSink
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.media.ProbeResult
import dev.jordond.filmstrip.test.ToneAnalysis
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

    val BED_FADE_IN = 1_200.milliseconds
    val BED_FADE_OUT = 900.milliseconds
  }
}
