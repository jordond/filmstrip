package dev.jordond.filmstrip.player.internal

import android.os.Build
import androidx.media3.common.util.ExperimentalApi
import dev.jordond.filmstrip.media3.internal.route.Media3Route
import dev.jordond.filmstrip.media3.internal.route.Media3RoutePicker
import dev.jordond.filmstrip.media3.internal.route.PreviewTargetKind
import dev.jordond.filmstrip.media3.internal.route.RouteGrade
import dev.jordond.filmstrip.media3.internal.route.deviceGlIsSurfaceless
import dev.jordond.filmstrip.media3.internal.route.drawsTwoPictures
import dev.jordond.filmstrip.media3.internal.route.routeGrade
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedComposition

@ExperimentalApi
internal class PreviewRouteChoice(
  private val routes: Media3RoutePicker,
  private val target: () -> PreviewTarget?,
) {
  var built: Media3Route? = null

  private val kind: PreviewTargetKind get() = target()?.kind ?: PreviewTargetKind.SurfaceView

  fun of(plan: ResolvedComposition): Media3Route = previewRouteOf(routes, plan.routeGrade, kind)

  fun holds(plan: ResolvedComposition): Boolean = of(plan) == built

  fun refusal(plan: ResolvedComposition): String? =
    previewRouteRefusal(routes, plan.routeGrade, kind, plan.drawsTwoPictures)
}

internal fun previewRouteOf(
  routes: Media3RoutePicker,
  grade: RouteGrade,
  target: PreviewTargetKind,
  sdkInt: Int = Build.VERSION.SDK_INT,
): Media3Route = routes.route(sdkInt, grade, target, ::deviceGlIsSurfaceless)

internal fun previewRouteRefusal(
  routes: Media3RoutePicker,
  grade: RouteGrade,
  target: PreviewTargetKind,
  drawsTwoPictures: Boolean,
  sdkInt: Int = Build.VERSION.SDK_INT,
): String? = routes.refusal(sdkInt, grade, target, drawsTwoPictures, ::deviceGlIsSurfaceless)
