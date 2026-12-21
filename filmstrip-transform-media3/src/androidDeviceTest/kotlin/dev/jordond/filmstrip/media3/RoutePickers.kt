package dev.jordond.filmstrip.media3

import androidx.test.platform.app.InstrumentationRegistry
import dev.jordond.filmstrip.FilmstripBuilder
import dev.jordond.filmstrip.VideoPipeline
import dev.jordond.filmstrip.media3.internal.route.Media3Route
import dev.jordond.filmstrip.media3.internal.route.Media3RoutePicker
import dev.jordond.filmstrip.media3.internal.route.media3Routes

internal fun pickerOf(route: Media3Route): Media3RoutePicker =
  when (route) {
    Media3Route.Single -> Media3RoutePicker.SingleInput
    Media3Route.TwoInput -> Media3RoutePicker.TwoInputOnly
  }

internal fun devicePipeline(): VideoPipeline {
  val asked = InstrumentationRegistry.getArguments().getString(PIPELINE_ARGUMENT) ?: return VideoPipeline.SingleInput
  return VideoPipeline.entries.firstOrNull { it.name == asked }
    ?: throw IllegalArgumentException("pipeline is one of ${VideoPipeline.entries.map { it.name }}, not $asked")
}

internal fun deviceRoutes(): Media3RoutePicker = FilmstripBuilder().videoPipeline(devicePipeline()).media3Routes().value

internal const val PIPELINE_ARGUMENT = "pipeline"
