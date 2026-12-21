package dev.jordond.filmstrip.ffmpeg

import dev.jordond.filmstrip.Filmstrip
import dev.jordond.filmstrip.edit.TrackContent
import dev.jordond.filmstrip.edit.compositionOf
import dev.jordond.filmstrip.effects.filters.filters
import dev.jordond.filmstrip.effects.filters.tape.TapeAudio
import dev.jordond.filmstrip.effects.filters.tape.Wobble
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.export.ExportStatus
import dev.jordond.filmstrip.ffmpeg.support.ExportConstants.TIMEOUT
import dev.jordond.filmstrip.ffmpeg.support.FfmpegExportFixture
import dev.jordond.filmstrip.ffmpeg.support.decodedAudio
import dev.jordond.filmstrip.ffmpeg.support.toneAt
import dev.jordond.filmstrip.media.MediaSink
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.media.ProbeResult
import dev.jordond.filmstrip.test.WavTone
import io.kotest.assertions.withClue
import io.kotest.matchers.floats.shouldBeGreaterThan
import io.kotest.matchers.floats.shouldBeLessThan
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import java.io.File
import kotlin.test.Test
import kotlin.time.Duration.Companion.milliseconds

class FfmpegWavTrackMediaTest {
  private val fixture = FfmpegExportFixture()
  private val filmstrip =
    Filmstrip {
      ffmpegBackend()
      filters()
    }

  @Test
  fun `a wav buffer on an audio track sounds from its start at the first video's rate`() =
    runTest(timeout = TIMEOUT) {
      if (!fixture.available()) return@runTest
      val video = MediaSource.ofPath(fixture.landscape.absolutePath)
      val rate =
        filmstrip
          .probe(video)
          .shouldBeInstanceOf<ProbeResult.Success>()
          .info.audio
          .shouldNotBeNull()
          .sampleRate
      val composition =
        compositionOf {
          clip(video)
          track(TrackContent.Audio) {
            clip(MediaSource.ofBytes(WavTone.bytes()))
            start(WAV_START)
          }
          audioEffects { add(TAPE) }
        }
      val output = File.createTempFile("filmstrip-wav-track", ".mp4").also { it.delete() }

      val finished =
        filmstrip
          .export(composition, ExportSpec(heightPx = 240), MediaSink.ofPath(output.absolutePath))
          .toList()
          .last()
      if (finished is ExportStatus.Failure) error(finished.error.message)

      rate shouldNotBe WavTone.SAMPLE_RATE
      finished
        .shouldBeInstanceOf<ExportStatus.Success>()
        .info.audio
        .shouldNotBeNull()
        .sampleRate shouldBe rate
      val samples = decodedAudio(output.absolutePath)
      withClue("the tone just before the track starts") {
        samples.toneAt(WAV_START - HALF_WINDOW, WavTone.FREQUENCY_HZ) shouldBeLessThan QUIET
      }
      withClue("the tone just after the track starts") {
        samples.toneAt(WAV_START + HALF_WINDOW, WavTone.FREQUENCY_HZ) shouldBeGreaterThan HEARD
      }
      withClue("the tone in the middle of the track") {
        samples.toneAt(WAV_START + WavTone.LENGTH / 2, WavTone.FREQUENCY_HZ) shouldBeGreaterThan HEARD
      }
      withClue("the tone after the track ends") {
        samples.toneAt(WAV_START + WavTone.LENGTH + HALF_WINDOW, WavTone.FREQUENCY_HZ) shouldBeLessThan QUIET
      }
      output.delete()
    }

  private companion object {
    val WAV_START = 1_000.milliseconds
    val HALF_WINDOW = 80.milliseconds
    val TAPE = TapeAudio(wow = Wobble(0f), flutter = Wobble(0f))
    const val HEARD = 0.15f
    const val QUIET = 0.02f
  }
}
