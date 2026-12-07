package dev.jordond.filmstrip.media3.internal.route

import android.os.Build
import dev.jordond.filmstrip.InternalFilmstripApi
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedComposition

/**
 * Picks the route a media3 backend draws a plan through, and names why a plan cannot take it.
 *
 * Each export and preview backend is built with one picker and reads every route decision from it. [Device] reads
 * the device through [media3RouteOf] and [media3RouteLimit]. [Fixed] holds one route whatever the device is, and
 * refuses a plan the device cannot run on it.
 */
@InternalFilmstripApi
public sealed interface Media3RoutePicker {
  /**
   * The route a plan draws through.
   *
   * @param sdkInt The device API level.
   * @param grade The grade the plan settled on.
   * @param target The preview target kind, or null for an export.
   * @param surfacelessGl Reads whether the device's GL context runs without a surface.
   */
  @InternalFilmstripApi
  public fun route(
    sdkInt: Int,
    grade: RouteGrade,
    target: PreviewTargetKind?,
    surfacelessGl: () -> Boolean,
  ): Media3Route

  /**
   * Names why two clips cannot mix on this route, or null when they can.
   *
   * @param sdkInt The device API level.
   * @param grade The grade the plan settled on.
   * @param target The preview target kind, or null for an export.
   * @param surfacelessGl Reads whether the device's GL context runs without a surface.
   */
  @InternalFilmstripApi
  public fun limit(
    sdkInt: Int,
    grade: RouteGrade,
    target: PreviewTargetKind?,
    surfacelessGl: () -> Boolean,
  ): String?

  /**
   * Names why a plan's export or preview is refused before it runs, or null when it may run.
   *
   * @param sdkInt The device API level.
   * @param grade The grade the plan settled on.
   * @param target The preview target kind, or null for an export.
   * @param drawsTwoPictures Whether the plan draws two pictures from clips at once, a mix of two clips or a layer.
   * @param surfacelessGl Reads whether the device's GL context runs without a surface.
   */
  @InternalFilmstripApi
  public fun refusal(
    sdkInt: Int,
    grade: RouteGrade,
    target: PreviewTargetKind?,
    drawsTwoPictures: Boolean,
    surfacelessGl: () -> Boolean,
  ): String? = if (drawsTwoPictures) limit(sdkInt, grade, target, surfacelessGl) else null

  /**
   * Picks the route the device can run, as [media3RouteOf] does.
   *
   * `media3Backend` and the Android player are built with this picker.
   */
  @InternalFilmstripApi
  public data object Device : Media3RoutePicker {
    override fun route(
      sdkInt: Int,
      grade: RouteGrade,
      target: PreviewTargetKind?,
      surfacelessGl: () -> Boolean,
    ): Media3Route = media3RouteOf(sdkInt, grade, target, surfacelessGl)

    override fun limit(
      sdkInt: Int,
      grade: RouteGrade,
      target: PreviewTargetKind?,
      surfacelessGl: () -> Boolean,
    ): String? = media3RouteLimit(sdkInt, grade, target, surfacelessGl)
  }

  /**
   * Holds [forced] on every device.
   *
   * On [Media3Route.Single] two pictures from clips never draw at once, with [MEDIA3_ONE_VIDEO_INPUT] as the reason.
   * On [Media3Route.TwoInput] every plan is refused with the limit [media3RouteLimit] names for the device, whether
   * or not it draws two pictures.
   *
   * @property forced The route every plan draws through.
   */
  @InternalFilmstripApi
  public data class Fixed(
    val forced: Media3Route,
  ) : Media3RoutePicker {
    override fun route(
      sdkInt: Int,
      grade: RouteGrade,
      target: PreviewTargetKind?,
      surfacelessGl: () -> Boolean,
    ): Media3Route = forced

    override fun limit(
      sdkInt: Int,
      grade: RouteGrade,
      target: PreviewTargetKind?,
      surfacelessGl: () -> Boolean,
    ): String? =
      when (forced) {
        Media3Route.Single -> MEDIA3_ONE_VIDEO_INPUT
        Media3Route.TwoInput -> media3RouteLimit(sdkInt, grade, target, surfacelessGl)
      }

    override fun refusal(
      sdkInt: Int,
      grade: RouteGrade,
      target: PreviewTargetKind?,
      drawsTwoPictures: Boolean,
      surfacelessGl: () -> Boolean,
    ): String? =
      when (forced) {
        Media3Route.Single -> super.refusal(sdkInt, grade, target, drawsTwoPictures, surfacelessGl)
        Media3Route.TwoInput -> media3RouteLimit(sdkInt, grade, target, surfacelessGl)
      }
  }
}

/**
 * The route an export of [plan] draws through on this device.
 *
 * @param plan The plan to export.
 */
@InternalFilmstripApi
public fun Media3RoutePicker.exportRouteOf(plan: ResolvedComposition): Media3Route =
  route(Build.VERSION.SDK_INT, plan.routeGrade, null, ::deviceGlIsSurfaceless)

internal fun Media3RoutePicker.exportRefusalOf(plan: ResolvedComposition): String? =
  refusal(Build.VERSION.SDK_INT, plan.routeGrade, null, plan.drawsTwoPictures, ::deviceGlIsSurfaceless)
