package dev.jordond.filmstrip.media3

import android.media.MediaFormat
import android.net.Uri
import androidx.media3.inspector.MediaExtractorCompat
import dev.jordond.filmstrip.edit.Clip
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.Track
import dev.jordond.filmstrip.effects.color.Brightness
import io.kotest.assertions.withClue
import io.kotest.matchers.floats.shouldBeGreaterThan
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.test.runTest
import java.io.File
import kotlin.test.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

class AndroidSurroundAudioMediaTest {
  private val probe = Media3ExportProbe()

  @Test
  fun aSurroundClipAfterAStereoOneExportsInStereoAndIsHeard() =
    runTest(timeout = TIMEOUT) {
      val file = probe.export(compositionOf(stereo(), surround()))

      assertStereoAndHeard(file, from = STEREO_LENGTH + LEAD)
    }

  @Test
  fun aSurroundClipOnItsOwnExportsInStereo() =
    runTest(timeout = TIMEOUT) {
      val file = probe.export(compositionOf(surround()))

      assertStereoAndHeard(file, from = LEAD)
    }

  private fun stereo() = Clip(probe.fixture(), effects = listOf(Brightness(0.1f)))

  private fun surround() = Clip(probe.fixture(SURROUND), effects = listOf(Brightness(0.1f)))

  private fun compositionOf(vararg clips: Clip) = Composition(listOf(Track(clips.toList())))

  private fun assertStereoAndHeard(
    file: File,
    from: Duration,
  ) {
    val channels = audioChannelsOf(file)
    val audio = decodeAudio(file)
    file.delete()
    channels shouldBe 2
    val heard = audio.amplitudeOver(from, READ_LENGTH, TONE_HZ)
    val off = audio.amplitudeOver(from, READ_LENGTH, OFF_TONE_HZ)
    withClue("the surround clip's tone read $heard against $off off its pitch") {
      heard shouldBeGreaterThan off * CLEAR_OF_NOISE
    }
  }

  private fun audioChannelsOf(file: File): Int {
    val extractor = MediaExtractorCompat()
    return try {
      extractor.setDataSource(Uri.fromFile(file), 0L)
      (0 until extractor.trackCount)
        .map(extractor::getTrackFormat)
        .single { it.getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true }
        .getInteger(MediaFormat.KEY_CHANNEL_COUNT)
    } finally {
      extractor.release()
    }
  }

  private companion object {
    const val SURROUND = "surround_51_matroska.mkv"
    const val TONE_HZ = 440
    const val OFF_TONE_HZ = 1_000
    const val CLEAR_OF_NOISE = 4f
    val STEREO_LENGTH = 2.seconds
    val LEAD = 300.milliseconds
    val READ_LENGTH = 1.seconds
    val TIMEOUT = 3.minutes
  }
}
