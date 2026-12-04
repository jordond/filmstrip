package dev.jordond.filmstrip.media3

import dev.jordond.filmstrip.edit.TrackContent
import dev.jordond.filmstrip.edit.compositionOf
import dev.jordond.filmstrip.effects.filters.filters
import dev.jordond.filmstrip.effects.filters.tape.TapeAudio
import dev.jordond.filmstrip.effects.filters.tape.Wobble
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.test.WavTone
import io.kotest.assertions.withClue
import io.kotest.matchers.floats.shouldBeGreaterThan
import io.kotest.matchers.floats.shouldBeLessThan
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes

class AndroidWavTrackMediaTest {
  private val probe = Media3ExportProbe { filters() }

  @Test
  fun aWavBufferOnAnAudioTrackSoundsFromItsStartAtTheFirstVideosRate() =
    runTest(timeout = TIMEOUT) {
      val composition =
        compositionOf {
          clip(probe.fixture(LONG))
          track(TrackContent.Audio) {
            clip(MediaSource.ofBytes(WavTone.bytes()))
            startAt(WAV_START)
          }
          audioEffects { add(TAPE) }
        }

      val plan = probe.plan(composition, ExportSpec(heightPx = 240))
      val file = probe.export(plan)
      val written = decodeAudio(file).also { file.delete() }
      val tone = { at: Duration -> written.amplitudeOver(at - HALF_WINDOW, HALF_WINDOW * 2, WavTone.FREQUENCY_HZ) }

      plan.output.audioFormat
        .shouldNotBeNull()
        .sampleRate shouldBe VIDEO_RATE
      written.sampleRate shouldBe VIDEO_RATE
      withClue("the tone just before the track starts") { tone(WAV_START - HALF_WINDOW) shouldBeLessThan QUIET }
      withClue("the tone just after the track starts") { tone(WAV_START + HALF_WINDOW) shouldBeGreaterThan HEARD }
      withClue("the tone in the middle of the track") { tone(WAV_START + WavTone.LENGTH / 2) shouldBeGreaterThan HEARD }
      withClue("the tone after the track ends") {
        tone(WAV_START + WavTone.LENGTH + HALF_WINDOW) shouldBeLessThan QUIET
      }
    }

  private companion object {
    val TIMEOUT = 3.minutes
    const val LONG = "android_export_long.mp4"
    const val VIDEO_RATE = 48_000
    val WAV_START = 1_000.milliseconds
    val HALF_WINDOW = 80.milliseconds
    val TAPE = TapeAudio(wow = Wobble(0f), flutter = Wobble(0f))
    const val HEARD = 0.15f
    const val QUIET = 0.02f
  }
}
