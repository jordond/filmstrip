package dev.jordond.filmstrip.player.contract

import dev.jordond.filmstrip.edit.Clip
import dev.jordond.filmstrip.media.AudioTrackId
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.test.ThreeAudio
import dev.jordond.filmstrip.test.ToneAnalysis
import io.kotest.assertions.withClue
import io.kotest.matchers.floats.shouldBeGreaterThan
import kotlin.test.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes

abstract class ChosenAudioTrackContractTest(
  private val engine: PreviewAudioUnderTest,
) {
  @Test
  fun aPreviewPlaysEachTrackAClipNamesAndNoneOfTheOthers() =
    contractTest(timeout = TIMEOUT) {
      ThreeAudio.tracks.forEach { track ->
        assertHears(engine.heard(Clip(engine.source, audioTrack = track.id)), track.id, "track ${track.id.value}")
      }
    }

  @Test
  fun aPreviewOfAClipThatNamesNoTrackPlaysTheOneTheContainerFlags() =
    contractTest(timeout = TIMEOUT) {
      val flagged = ThreeAudio.tracks.single { it.isDefault }.id

      assertHears(engine.heard(Clip(engine.source)), flagged, "the default track")
    }

  private fun assertHears(
    audio: HeardTone,
    id: AudioTrackId,
    what: String,
  ) {
    val heard = audio.amplitudeOf(ThreeAudio.toneOf(id))
    ThreeAudio.tracks.filter { it.id != id }.forEach { other ->
      val leaked = audio.amplitudeOf(other.toneHz)
      withClue("$what at ${ThreeAudio.toneOf(id)} Hz read $heard against $leaked at ${other.toneHz} Hz") {
        heard shouldBeGreaterThan leaked * CLEAR_OF_THE_OTHERS
      }
    }
  }

  private fun HeardTone.amplitudeOf(frequencyHz: Int): Float =
    ToneAnalysis.amplitudeOver(
      samples = samples,
      from = framesIn(READ_FROM),
      length = framesIn(READ_LENGTH),
      frequencyHz = frequencyHz,
      sampleRate = sampleRate,
    )

  private fun HeardTone.framesIn(length: Duration): Int =
    (length.inWholeMicroseconds * sampleRate / MICROS_PER_SECOND).toInt()

  private companion object {
    val TIMEOUT = 3.minutes

    val READ_FROM = 500.milliseconds
    val READ_LENGTH = 1_000.milliseconds
    const val CLEAR_OF_THE_OTHERS = 10f
    const val MICROS_PER_SECOND = 1_000_000L
  }
}

interface PreviewAudioUnderTest {
  val source: MediaSource

  suspend fun heard(clip: Clip): HeardTone
}

class HeardTone(
  val samples: FloatArray,
  val sampleRate: Int,
)
