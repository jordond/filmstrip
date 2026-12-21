package dev.jordond.filmstrip.player

import dev.jordond.filmstrip.edit.CLIP_SPEED_RANGE
import dev.jordond.filmstrip.edit.Clip
import dev.jordond.filmstrip.edit.ClipSpeed
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.TimeRange
import dev.jordond.filmstrip.edit.Track
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.player.internal.Media3PreviewPlan
import dev.jordond.filmstrip.player.internal.Media3PreviewPlanner
import dev.jordond.filmstrip.player.internal.PlanResult
import io.kotest.assertions.withClue
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.fail
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

class AndroidPreviewAudioStartMediaTest {
  @Test
  fun aClipAtSpeedOneOpensItsPreviewAudioWithinAnOutputFrame() =
    runTest(timeout = TIMEOUT) {
      TRIM_STARTS.forEach { start ->
        val opening = previewAudioOpening(start, 1.0)
        withClue("at speed 1 trimmed from $start the preview's audio opened at ${opening.at}") {
          (opening.at <= OUTPUT_FRAME).shouldBeTrue()
        }
      }
    }

  @Test
  fun aSlowedClipOpensItsPreviewAudioLateByAtMostTwoAccessUnitsAtItsSpeed() =
    runTest(timeout = TIMEOUT) {
      val speed = CLIP_SPEED_RANGE.start
      TRIM_STARTS.forEach { start ->
        val opening = previewAudioOpening(start, speed)
        withClue("at $speed trimmed from $start the preview's audio opened at ${opening.at}") {
          (opening.at > OUTPUT_FRAME && opening.at <= opening.accessUnit * 2 / speed).shouldBeTrue()
        }
      }
    }

  private suspend fun previewAudioOpening(
    start: Duration,
    speed: Double,
  ): Opening {
    val edit =
      Composition(
        listOf(
          Track(
            listOf(Clip(androidFixtureClip(), TimeRange.of(start, start + TRIM), speed = ClipSpeed.Constant(speed))),
          ),
        ),
      )
    val plan =
      withContext(Dispatchers.Default) {
        Media3PreviewPlanner(
          CONTRACT_COMPONENTS,
          routes = contractRoutes(),
        ).plan(edit, PreviewQualityPolicy.Full, ExportSpec())
      }.shouldBeInstanceOf<PlanResult.Ready<Media3PreviewPlan>>().plan
    val composition = plan.resolved.toMedia3PreviewOnDeviceRoute(plan.bounds).composition
    val heard = withContext(Dispatchers.IO) { playedThrough(composition) }
    val first = heard.samples.indexOfFirst { abs(it) > LOUD }
    if (first < 0) fail("the preview at $speed trimmed from $start played no sound")
    return Opening(at = 1.seconds * first / heard.sampleRate, accessUnit = 1.seconds * AAC_FRAMES / heard.sampleRate)
  }

  private class Opening(
    val at: Duration,
    val accessUnit: Duration,
  )

  private companion object {
    val TIMEOUT = 3.minutes
    val TRIM = 125.milliseconds
    val OUTPUT_FRAME = FIXTURE_FRAME_STEP

    val TRIM_STARTS = listOf(200.milliseconds, 210.milliseconds, 1_000.milliseconds)
    const val AAC_FRAMES = 1_024
    const val LOUD = 0.05f
  }
}
