package dev.jordond.filmstrip.media3

import android.os.Build
import dev.jordond.filmstrip.CompositionProblem
import dev.jordond.filmstrip.FilmstripError
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.compositionOf
import dev.jordond.filmstrip.export.ExportSpec
import dev.jordond.filmstrip.export.Verdict
import dev.jordond.filmstrip.geometry.NormalizedRect
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.media3.Media3ExportProbe.Companion.TIMEOUT
import dev.jordond.filmstrip.media3.internal.route.FRAME_PROCESSOR_MIN_SDK
import dev.jordond.filmstrip.media3.internal.route.MEDIA3_API_28_LANE_MATCH
import dev.jordond.filmstrip.media3.internal.route.MEDIA3_TWO_LANE_MIN_SDK
import dev.jordond.filmstrip.media3.internal.route.Media3Route
import dev.jordond.filmstrip.media3.internal.route.Media3RoutePicker
import dev.jordond.filmstrip.media3.internal.route.RouteGrade
import dev.jordond.filmstrip.media3.internal.route.deviceGlIsSurfaceless
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.coroutines.test.runTest
import org.junit.AssumptionViolatedException
import org.junit.Test

class AndroidLayerLimitTest {
  private val probe = Media3ExportProbe()

  private val single = Media3ExportProbe(Media3RoutePicker.SingleInput)

  @Test
  fun aLayerIsRefusedOnApi28ForMedia3sLaneMatch() =
    runTest(timeout = TIMEOUT) {
      if (Build.VERSION.SDK_INT !in FRAME_PROCESSOR_MIN_SDK until MEDIA3_TWO_LANE_MIN_SDK) {
        throw AssumptionViolatedException("media3 matches lanes at or after only below API $MEDIA3_TWO_LANE_MIN_SDK")
      }

      refusalOf(probe, layered()) shouldBe MEDIA3_API_28_LANE_MATCH
    }

  @Test
  fun aLayerIsRefusedAtPlanTimeForTheOneVideoInput() =
    runTest(timeout = TIMEOUT) {
      refusalOf(single, layered()) shouldBe singleInputLimit()
    }

  private suspend fun refusalOf(
    probe: Media3ExportProbe,
    edit: Composition,
  ): String? {
    val verdict = probe.filmstrip.plan(edit, ExportSpec(heightPx = 240)).shouldBeInstanceOf<Verdict.Incapable>()
    val refusal = verdict.reasons.single().shouldBeInstanceOf<FilmstripError.InvalidComposition>()
    refusal.problem shouldBe CompositionProblem.BackendLimit
    return refusal.message
  }

  private fun layered(): Composition {
    val source = MediaSource.ofPath(probe.fixtureFile().path)
    return compositionOf {
      clip(source)
      track {
        placement(NormalizedRect(0.5f, 0.1f, 0.9f, 0.5f), 1f)
        clip(source)
      }
    }
  }
}

private fun singleInputLimit(): String? =
  Media3RoutePicker.SingleInput.limit(Build.VERSION.SDK_INT, RouteGrade.Sdr, null, ::deviceGlIsSurfaceless)
