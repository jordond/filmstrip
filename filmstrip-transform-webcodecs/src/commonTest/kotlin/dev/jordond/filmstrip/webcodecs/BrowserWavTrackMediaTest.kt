package dev.jordond.filmstrip.webcodecs

import dev.jordond.filmstrip.Filmstrip
import dev.jordond.filmstrip.edit.TrackContent
import dev.jordond.filmstrip.edit.compositionOf
import dev.jordond.filmstrip.effects.filters.filters
import dev.jordond.filmstrip.effects.filters.tape.TapeAudio
import dev.jordond.filmstrip.effects.filters.tape.Wobble
import dev.jordond.filmstrip.export.ExportStatus
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.media.MediaSink
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.test.ToneAnalysis
import dev.jordond.filmstrip.test.WavTone
import io.kotest.assertions.withClue
import io.kotest.matchers.floats.shouldBeGreaterThan
import io.kotest.matchers.floats.shouldBeLessThan
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.DurationUnit

class BrowserWavTrackMediaTest {
  @Test
  fun aWavBufferOnAnAudioTrackSoundsFromItsStartAtTheFirstVideosRate() =
    runTest {
      val video = makeClipWithAudio(frames = FRAMES, frameRate = FrameRate.of(FRAME_RATE), sampleRate = VIDEO_RATE)
      val composition =
        compositionOf {
          clip(MediaSource.ofBytes(video))
          track(TrackContent.Audio) {
            clip(MediaSource.ofBytes(WavTone.bytes()))
            start(WAV_START)
          }
          audioEffects { add(TAPE) }
        }
      val filmstrip =
        Filmstrip {
          webCodecsBackend()
          filters()
        }

      val plan = planOf(filmstrip, composition, autoAudioSpec())
      val success =
        filmstrip
          .export(plan, MediaSink.Uri(""))
          .toList()
          .filterIsInstance<ExportStatus.Success>()
          .single()
      val decoded = decodeAudioSamples(outputOf(success))
      val tone = { at: Duration ->
        ToneAnalysis.amplitudeOver(
          decoded.samples,
          ((at - HALF_WINDOW).toDouble(DurationUnit.SECONDS) * decoded.sampleRate).toInt(),
          (2 * HALF_WINDOW.toDouble(DurationUnit.SECONDS) * decoded.sampleRate).toInt(),
          WavTone.FREQUENCY_HZ,
          decoded.sampleRate,
        )
      }

      plan.output.audioFormat
        .shouldNotBeNull()
        .sampleRate shouldBe VIDEO_RATE
      decoded.sampleRate shouldBe VIDEO_RATE
      withClue("the tone just before the track starts") { tone(WAV_START - HALF_WINDOW) shouldBeLessThan QUIET }
      withClue("the tone just after the track starts") { tone(WAV_START + HALF_WINDOW) shouldBeGreaterThan HEARD }
      withClue("the tone in the middle of the track") { tone(WAV_START + WavTone.LENGTH / 2) shouldBeGreaterThan HEARD }
      withClue("the tone after the track ends") {
        tone(WAV_START + WavTone.LENGTH + HALF_WINDOW) shouldBeLessThan QUIET
      }
    }
}

private const val FRAMES = 60
private const val FRAME_RATE = 30
private const val VIDEO_RATE = 48_000
private val WAV_START = 1_000.milliseconds
private val HALF_WINDOW = 80.milliseconds
private val TAPE = TapeAudio(wow = Wobble(0f), flutter = Wobble(0f))
private const val HEARD = 0.15f
private const val QUIET = 0.02f
