package dev.jordond.filmstrip.player

import androidx.media3.common.util.ExperimentalApi
import dev.jordond.filmstrip.edit.Clip
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.Track
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.media3.internal.preview.KeySeekReach
import dev.jordond.filmstrip.player.internal.Media3PreviewPlan
import dev.jordond.filmstrip.player.internal.Media3PreviewPlanner
import dev.jordond.filmstrip.player.internal.PlanResult
import dev.jordond.filmstrip.player.internal.previewPlayerBuilder
import dev.jordond.filmstrip.test.ToneAnalysis
import io.kotest.assertions.withClue
import io.kotest.matchers.floats.shouldBeGreaterThan
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlin.test.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

@ExperimentalApi
class AndroidSurroundPreviewMediaTest {
  @Test
  fun aSurroundClipAfterAStereoOnePlaysThroughAndIsHeard() =
    runTest(timeout = TIMEOUT) {
      val composition = Composition(listOf(Track(listOf(Clip(androidFixture(STEREO)), Clip(androidFixture(SURROUND))))))
      val plan = planOf(composition)
      val played = plan.resolved.toMedia3PreviewOnDeviceRoute(plan.bounds).composition

      val audio =
        withContext(Dispatchers.IO) {
          playedThrough(played) { looper -> previewPlayerBuilder(contractContext(), looper, KeySeekReach()) }
        }

      val from = samplesAt(STEREO_LENGTH + LEAD, audio.sampleRate)
      val length = samplesAt(READ_LENGTH, audio.sampleRate)
      val heard = ToneAnalysis.amplitudeOver(audio.samples, from, length, TONE_HZ, audio.sampleRate)
      val off = ToneAnalysis.amplitudeOver(audio.samples, from, length, OFF_TONE_HZ, audio.sampleRate)
      withClue("the surround clip's tone read $heard against $off off its pitch") {
        heard shouldBeGreaterThan off * CLEAR_OF_NOISE
      }
    }

  private suspend fun planOf(composition: Composition): Media3PreviewPlan =
    withContext(Dispatchers.Default) {
      Media3PreviewPlanner(CONTRACT_COMPONENTS, routes = contractRoutes()).plan(
        composition,
        PreviewQualityPolicy.Full,
        ExportSpec(),
      )
    }.shouldBeInstanceOf<PlanResult.Ready<Media3PreviewPlan>>().plan

  private fun samplesAt(
    time: Duration,
    sampleRate: Int,
  ): Int = (time.inWholeMicroseconds * sampleRate / MICROS_PER_SECOND).toInt()

  private companion object {
    const val STEREO = "apple_export_a.mp4"
    const val SURROUND = "surround_51_matroska.mkv"
    const val TONE_HZ = 440
    const val OFF_TONE_HZ = 1_000
    const val CLEAR_OF_NOISE = 4f
    const val MICROS_PER_SECOND = 1_000_000L
    val STEREO_LENGTH = 2.seconds
    val LEAD = 300.milliseconds
    val READ_LENGTH = 1.seconds
    val TIMEOUT = 2.minutes
  }
}
