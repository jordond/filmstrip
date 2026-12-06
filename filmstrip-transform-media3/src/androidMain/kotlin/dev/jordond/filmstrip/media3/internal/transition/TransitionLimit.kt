package dev.jordond.filmstrip.media3.internal.transition

import dev.jordond.filmstrip.media.HdrTransfer
import dev.jordond.filmstrip.media3.internal.ForcedExportRoute
import dev.jordond.filmstrip.media3.internal.route.MEDIA3_ONE_VIDEO_INPUT
import dev.jordond.filmstrip.media3.internal.route.Media3Route
import dev.jordond.filmstrip.media3.internal.route.RouteGrade
import dev.jordond.filmstrip.media3.internal.route.media3RouteLimit
import dev.jordond.filmstrip.transform.internal.negotiation.TransitionAsk
import dev.jordond.filmstrip.transform.internal.negotiation.TransitionShape

internal val MEDIA3_TWO_LANE_MIN_SDK: Int = 29

internal val MEDIA3_API_28_LANE_MATCH: String =
  "Media3 below API $MEDIA3_TWO_LANE_MIN_SDK pairs a second video with its first frame at or after the other " +
    "picture's time, and a held picture lands a microsecond late on every third frame at 30 fps, so that video " +
    "skips frames. It cannot mix two pictures that both come from clips on this device. Dissolve into a colour, " +
    "or export with a backend that mixes two clips."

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
  sdkInt: Int,
  surfacelessGl: () -> Boolean,
): String? =
  when (ForcedExportRoute.route) {
    Media3Route.Single -> MEDIA3_ONE_VIDEO_INPUT
    Media3Route.TwoInput -> null
    null -> media3RouteLimit(sdkInt, askedGrade(hdrTransfer), null, surfacelessGl)
  }

private fun askedGrade(transfer: HdrTransfer?): RouteGrade =
  when (transfer) {
    null -> RouteGrade.Sdr
    HdrTransfer.Hlg -> RouteGrade.KeptHlg
    HdrTransfer.Pq -> RouteGrade.KeptPq
  }
