package dev.jordond.filmstrip.media3.internal.route

import dev.jordond.filmstrip.transform.internal.negotiation.LayerAsk

internal fun media3LayerLimit(
  routeLimit: String?,
  sdkInt: Int,
): String? = routeLimit ?: if (sdkInt < MEDIA3_TWO_LANE_MIN_SDK) MEDIA3_API_28_LANE_MATCH else null

internal fun LayerAsk.exportRouteLimit(
  routes: Media3RoutePicker,
  sdkInt: Int,
  surfacelessGl: () -> Boolean,
): String? = routes.limit(sdkInt, routeGradeOf(hdrTransfer), null, surfacelessGl)
