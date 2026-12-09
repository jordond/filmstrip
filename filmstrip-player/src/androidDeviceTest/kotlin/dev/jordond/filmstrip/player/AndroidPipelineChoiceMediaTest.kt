package dev.jordond.filmstrip.player

import android.os.Build
import dev.jordond.filmstrip.ExperimentalFilmstripApi
import dev.jordond.filmstrip.Filmstrip
import dev.jordond.filmstrip.edit.Transition
import dev.jordond.filmstrip.edit.TransitionKind
import dev.jordond.filmstrip.edit.compositionOf
import dev.jordond.filmstrip.geometry.NormalizedRect
import dev.jordond.filmstrip.geometry.Size
import dev.jordond.filmstrip.installContext
import dev.jordond.filmstrip.media.ImageSource
import dev.jordond.filmstrip.media3.Media3Config
import dev.jordond.filmstrip.media3.Media3Pipeline
import dev.jordond.filmstrip.media3.internal.route.Media3Route
import dev.jordond.filmstrip.media3.internal.route.Media3RoutePicker
import dev.jordond.filmstrip.media3.internal.route.RouteGrade
import dev.jordond.filmstrip.media3.internal.route.deviceGlIsSurfaceless
import dev.jordond.filmstrip.media3.media3Backend
import dev.jordond.filmstrip.player.internal.Media3PlayerEngine
import dev.jordond.filmstrip.test.OverlayPixels
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import io.kotest.matchers.types.shouldNotBeInstanceOf
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlin.test.Test
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

class AndroidPipelineChoiceMediaTest {
  @Test
  fun aDiscoveredPreviewRefusesATwoClipDissolveForTheSingleInputPipeline() =
    runTest(timeout = TIMEOUT) {
      Filmstrip.installContext(contractContext())
      val source = androidFixtureClip()
      val edit =
        compositionOf {
          clip(source)
          clip(source) { transitionIn(Transition(TransitionKind.Dissolve, 400.milliseconds)) }
        }

      val failure =
        withContext(Dispatchers.Main) {
          Filmstrip {}.preview(edit).use { player ->
            player.state.first { it.status is PlaybackStatus.Error }.status
          }
        }

      val error = failure.shouldBeInstanceOf<PlaybackStatus.Error>().error
      error.shouldBeInstanceOf<PlaybackError.UnsupportedFormat>().message shouldBe singleInputLimit()
    }

  @Test
  fun aDiscoveredPreviewRefusesAVideoLayerForTheSingleInputPipeline() =
    runTest(timeout = TIMEOUT) {
      Filmstrip.installContext(contractContext())
      val source = androidFixtureClip()
      val edit =
        compositionOf {
          clip(source)
          track {
            placement(NormalizedRect(0.5f, 0.1f, 0.9f, 0.5f), 1f)
            clip(source)
          }
        }

      val failure =
        withContext(Dispatchers.Main) {
          Filmstrip {}.preview(edit).use { player ->
            player.state.first { it.status is PlaybackStatus.Error }.status
          }
        }

      val error = failure.shouldBeInstanceOf<PlaybackStatus.Error>().error
      error.shouldBeInstanceOf<PlaybackError.UnsupportedFormat>().message shouldBe singleInputLimit()
    }

  @Test
  fun aDiscoveredPreviewRefusesAStillLayerForTheSingleInputPipeline() =
    runTest(timeout = TIMEOUT) {
      Filmstrip.installContext(contractContext())
      val source = androidFixtureClip()
      val edit =
        compositionOf {
          clip(source)
          track {
            placement(NormalizedRect(0.5f, 0.1f, 0.9f, 0.5f), 1f)
            image(ImageSource.ofBytes(OverlayPixels.pngOf(Size(32, 32), 0xFFC0C0C0.toInt())), 1.seconds)
          }
        }

      val failure =
        withContext(Dispatchers.Main) {
          Filmstrip {}.preview(edit).use { player ->
            player.state.first { it.status is PlaybackStatus.Error }.status
          }
        }

      val error = failure.shouldBeInstanceOf<PlaybackStatus.Error>().error
      error.shouldBeInstanceOf<PlaybackError.UnsupportedFormat>().message shouldBe singleInputLimit()
    }

  @Test
  @OptIn(ExperimentalFilmstripApi::class)
  fun aPreviewOfTheFrameProcessorPipelineDrawsATwoClipDissolveOnTwoInputs() =
    runTest(timeout = TIMEOUT) {
      assumeTwoClipsMix(Media3RoutePicker.Device)
      Filmstrip.installContext(contractContext())
      val source = androidFixtureClip()
      val edit =
        compositionOf {
          clip(source)
          clip(source) { transitionIn(Transition(TransitionKind.Dissolve, 400.milliseconds)) }
        }

      val outcome =
        withContext(Dispatchers.Main) {
          Filmstrip { media3Backend(Media3Config(Media3Pipeline.FrameProcessor)) }.preview(edit).use { player ->
            val engine = player.engine().shouldBeInstanceOf<Media3PlayerEngine>()
            val state =
              player.state.first {
                it.status is PlaybackStatus.Error ||
                  engine.previewRoute == Media3Route.TwoInput
              }
            state.status.shouldNotBeInstanceOf<PlaybackStatus.Error>()
            engine.previewRoute
          }
        }

      outcome shouldBe Media3Route.TwoInput
    }

  private companion object {
    val TIMEOUT = 5.minutes
  }
}

private fun singleInputLimit(): String? =
  Media3RoutePicker.SingleInput.limit(Build.VERSION.SDK_INT, RouteGrade.Sdr, null, ::deviceGlIsSurfaceless)
