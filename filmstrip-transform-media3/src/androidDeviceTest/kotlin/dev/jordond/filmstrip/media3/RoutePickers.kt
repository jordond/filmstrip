package dev.jordond.filmstrip.media3

import androidx.test.platform.app.InstrumentationRegistry
import dev.jordond.filmstrip.media3.internal.route.Media3Route
import dev.jordond.filmstrip.media3.internal.route.Media3RoutePicker

internal fun pickerOf(route: Media3Route): Media3RoutePicker =
  when (route) {
    Media3Route.Single -> Media3RoutePicker.SingleInput
    Media3Route.TwoInput -> Media3RoutePicker.TwoInputOnly
  }

internal fun deviceRoutes(): Media3RoutePicker =
  when (val asked = InstrumentationRegistry.getArguments().getString(PIPELINE_ARGUMENT)) {
    null, "SingleInput" -> Media3RoutePicker.SingleInput
    "FrameProcessor" -> Media3RoutePicker.Device
    else -> throw IllegalArgumentException("pipeline is SingleInput or FrameProcessor, not $asked")
  }

internal const val PIPELINE_ARGUMENT = "pipeline"
