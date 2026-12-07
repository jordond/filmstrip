package dev.jordond.filmstrip.media3.internal.transition

import dev.jordond.filmstrip.media3.internal.route.Media3RoutePicker
import dev.jordond.filmstrip.media3.internal.route.routeGradeOf
import dev.jordond.filmstrip.transform.internal.negotiation.TransitionAsk
import dev.jordond.filmstrip.transform.internal.negotiation.TransitionShape

internal val MEDIA3_TWO_LANE_MIN_SDK: Int = 29

internal val MEDIA3_API_28_LANE_MATCH: String =
  "Media3 below API $MEDIA3_TWO_LANE_MIN_SDK pairs a second video with its first frame at or after the other " +
    "picture's time, and a held picture lands a microsecond late on every third frame at 30 fps, so that video " +
    "skips frames. It cannot draw two pictures from clips at once on this device, a mix of two clips or a layer " +
    "over the primary track. Dissolve into a colour, set the layer's content to Audio, or export with a backend " +
    "that draws two clips at once."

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
