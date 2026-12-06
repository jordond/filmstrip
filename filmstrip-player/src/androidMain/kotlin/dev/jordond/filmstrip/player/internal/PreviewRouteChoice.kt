package dev.jordond.filmstrip.player.internal

import android.os.Build
import androidx.media3.common.util.ExperimentalApi
import dev.jordond.filmstrip.media3.internal.route.MEDIA3_ONE_VIDEO_INPUT
import dev.jordond.filmstrip.media3.internal.route.Media3Route
import dev.jordond.filmstrip.media3.internal.route.PreviewTargetKind
import dev.jordond.filmstrip.media3.internal.route.RouteGrade
import dev.jordond.filmstrip.media3.internal.route.deviceGlIsSurfaceless
import dev.jordond.filmstrip.media3.internal.route.media3RouteLimit
import dev.jordond.filmstrip.media3.internal.route.media3RouteOf
import dev.jordond.filmstrip.media3.internal.route.mixesTwoClips
import dev.jordond.filmstrip.media3.internal.route.routeGrade
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedComposition
import kotlin.concurrent.Volatile

@ExperimentalApi
internal class PreviewRouteChoice(
  private val target: () -> PreviewTarget?,
) {
  var built: Media3Route? = null

  private val kind: PreviewTargetKind get() = target()?.kind ?: PreviewTargetKind.SurfaceView

  fun of(plan: ResolvedComposition): Media3Route = previewRouteOf(plan.routeGrade, kind)

  fun holds(plan: ResolvedComposition): Boolean = of(plan) == built

  fun refusal(plan: ResolvedComposition): String? = previewRouteRefusal(plan.routeGrade, kind, plan.mixesTwoClips)
}

internal fun previewRouteOf(
  grade: RouteGrade,
  target: PreviewTargetKind,
  sdkInt: Int = Build.VERSION.SDK_INT,
): Media3Route =
  when (ForcedPreviewRoute.route) {
    Media3Route.Single -> Media3Route.Single
    Media3Route.TwoInput, null -> media3RouteOf(sdkInt, grade, target, ::deviceGlIsSurfaceless)
  }

internal fun previewRouteRefusal(
  grade: RouteGrade,
  target: PreviewTargetKind,
  mixesTwoClips: Boolean,
  sdkInt: Int = Build.VERSION.SDK_INT,
): String? =
  when {
    !mixesTwoClips -> null
    ForcedPreviewRoute.route == Media3Route.Single -> MEDIA3_ONE_VIDEO_INPUT
    else -> media3RouteLimit(sdkInt, grade, target, ::deviceGlIsSurfaceless)
  }

internal object ForcedPreviewRoute {
  @Volatile
  var route: Media3Route? = null
}
