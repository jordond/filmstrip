package dev.jordond.filmstrip.media3.internal.route

import dev.jordond.filmstrip.media3.internal.transition.MEDIA3_API_28_LANE_MATCH
import dev.jordond.filmstrip.media3.internal.transition.MEDIA3_TWO_LANE_MIN_SDK
import dev.jordond.filmstrip.transform.internal.negotiation.LayerAsk
import dev.jordond.filmstrip.transform.internal.negotiation.layerLimit

internal fun media3LayerLimit(
  ask: LayerAsk,
  routeLimit: String?,
  sdkInt: Int,
): String? =
  when {
    routeLimit != null -> routeLimit
    sdkInt < MEDIA3_TWO_LANE_MIN_SDK -> MEDIA3_API_28_LANE_MATCH
    else -> layerLimit(ask)
  }

internal fun LayerAsk.exportRouteLimit(
  routes: Media3RoutePicker,
  sdkInt: Int,
  surfacelessGl: () -> Boolean,
): String? = routes.limit(sdkInt, routeGradeOf(hdrTransfer), null, surfacelessGl)
