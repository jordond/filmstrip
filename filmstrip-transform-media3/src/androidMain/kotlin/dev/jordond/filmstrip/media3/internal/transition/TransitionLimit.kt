package dev.jordond.filmstrip.media3.internal.transition

import dev.jordond.filmstrip.media3.internal.route.MEDIA3_API_28_LANE_MATCH
import dev.jordond.filmstrip.media3.internal.route.MEDIA3_TWO_LANE_MIN_SDK
import dev.jordond.filmstrip.media3.internal.route.Media3RoutePicker
import dev.jordond.filmstrip.media3.internal.route.routeGradeOf
import dev.jordond.filmstrip.transform.internal.negotiation.TransitionAsk
import dev.jordond.filmstrip.transform.internal.negotiation.TransitionShape

internal fun media3TransitionLimit(
  ask: TransitionAsk,
  routeLimit: String?,
  sdkInt: Int,
): String? =
  when {
    !ask.drawsPicture -> null
    ask.shape == TransitionShape.WithColour -> null
    routeLimit != null -> routeLimit
    sdkInt < MEDIA3_TWO_LANE_MIN_SDK -> MEDIA3_API_28_LANE_MATCH
    else -> null
  }

internal fun TransitionAsk.exportRouteLimit(
  routes: Media3RoutePicker,
  sdkInt: Int,
  surfacelessGl: () -> Boolean,
): String? = routes.limit(sdkInt, routeGradeOf(hdrTransfer), null, surfacelessGl)
