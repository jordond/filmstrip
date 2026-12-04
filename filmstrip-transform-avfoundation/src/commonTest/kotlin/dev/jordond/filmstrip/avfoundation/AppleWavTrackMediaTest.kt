package dev.jordond.filmstrip.avfoundation

import dev.jordond.filmstrip.Filmstrip
import dev.jordond.filmstrip.edit.TrackContent
import dev.jordond.filmstrip.edit.compositionOf
import dev.jordond.filmstrip.effects.filters.filters
import dev.jordond.filmstrip.effects.filters.tape.TapeAudio
import dev.jordond.filmstrip.effects.filters.tape.Wobble
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.export.ExportStatus
import dev.jordond.filmstrip.media.MediaSink
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.media.ProbeResult
import dev.jordond.filmstrip.test.TestScratch
import dev.jordond.filmstrip.test.WavTone
import io.kotest.assertions.withClue
import io.kotest.matchers.floats.shouldBeGreaterThan
import io.kotest.matchers.floats.shouldBeLessThan
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import platform.Foundation.NSFileManager
import platform.Foundation.NSUUID
import kotlin.test.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes

@OptIn(ExperimentalForeignApi::class)
class AppleWavTrackMediaTest {
  private val filmstrip =
    Filmstrip {
      avFoundationBackend()
      filters()
    }

  @Test
  fun `a wav buffer on an audio track sounds from its start at the first video's rate`() =
    runTest(timeout = TIMEOUT) {
      val video = MediaSource.ofPath(fixture(LONG))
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
      val output = TestScratch.directory + "filmstrip-apple-wav-track-" + NSUUID().UUIDString + ".mp4"

      val finished =
        withContext(Dispatchers.Default) {
          filmstrip.export(composition, ExportSpec(heightPx = 240), MediaSink.ofPath(output)).toList().last()
        }
      if (finished is ExportStatus.Failure) error(finished.error.message)
      val written = withContext(Dispatchers.Default) { audioOf(output) }
      NSFileManager.defaultManager.removeItemAtPath(output, error = null)
      val tone = { at: Duration -> written.toneOver(at - HALF_WINDOW, HALF_WINDOW * 2, WavTone.FREQUENCY_HZ) }

      rate shouldNotBe WavTone.SAMPLE_RATE
      finished
        .shouldBeInstanceOf<ExportStatus.Success>()
        .info.audio
        .shouldNotBeNull()
        .sampleRate shouldBe rate
      withClue("the tone just before the track starts") { tone(WAV_START - HALF_WINDOW) shouldBeLessThan QUIET }
      withClue("the tone just after the track starts") { tone(WAV_START + HALF_WINDOW) shouldBeGreaterThan HEARD }
      withClue("the tone in the middle of the track") { tone(WAV_START + WavTone.LENGTH / 2) shouldBeGreaterThan HEARD }
      withClue("the tone after the track ends") {
        tone(WAV_START + WavTone.LENGTH + HALF_WINDOW) shouldBeLessThan QUIET
      }
    }

  private companion object {
    val TIMEOUT = 3.minutes
    const val LONG = "apple_export_long.mp4"
    val WAV_START = 1_000.milliseconds
    val HALF_WINDOW = 80.milliseconds
    val TAPE = TapeAudio(wow = Wobble(0f), flutter = Wobble(0f))
    const val HEARD = 0.15f
    const val QUIET = 0.02f
  }
}
