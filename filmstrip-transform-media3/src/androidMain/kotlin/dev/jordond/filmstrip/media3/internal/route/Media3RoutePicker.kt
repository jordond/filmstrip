package dev.jordond.filmstrip.media3.internal.route

import android.os.Build
import dev.jordond.filmstrip.InternalFilmstripApi
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedComposition

/**
 * Picks the route a media3 backend draws a plan through, and names why a plan cannot take it.
 *
 * Each export and preview backend is built with one picker and reads every route decision from it. [SingleInput]
 * draws one video input per frame whatever the device is. [Device] reads the device through [media3RouteOf] and
 * [media3RouteLimit]. [TwoInputOnly] holds the frame processor route for a test.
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
   * `media3Backend` and the Android player are built with this picker when the frame processor is named.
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
   * Draws every plan on [Media3Route.Single], the pipeline `media3Backend` and the Android player use unless the
   * frame processor is named.
   *
   * A plan that draws two pictures from clips at once is refused. The reason is the device's own limit where it names
   * one, then the API 28 lane match, then [MEDIA3_SINGLE_INPUT_PIPELINE], which says how to opt in.
   */
  @InternalFilmstripApi
  public data object SingleInput : Media3RoutePicker {
    override fun route(
      sdkInt: Int,
      grade: RouteGrade,
      target: PreviewTargetKind?,
      surfacelessGl: () -> Boolean,
    ): Media3Route = Media3Route.Single

    override fun limit(
      sdkInt: Int,
      grade: RouteGrade,
      target: PreviewTargetKind?,
      surfacelessGl: () -> Boolean,
    ): String? =
      media3RouteLimit(sdkInt, grade, target, surfacelessGl)
        ?: if (sdkInt < MEDIA3_TWO_LANE_MIN_SDK) MEDIA3_API_28_LANE_MATCH else MEDIA3_SINGLE_INPUT_PIPELINE
  }

  /**
   * Holds [Media3Route.TwoInput] on every device, for a test.
   *
   * Every plan is refused with the limit [media3RouteLimit] names for the device, whether or not it draws two pictures.
   */
  @InternalFilmstripApi
  public data object TwoInputOnly : Media3RoutePicker {
    override fun route(
      sdkInt: Int,
      grade: RouteGrade,
      target: PreviewTargetKind?,
      surfacelessGl: () -> Boolean,
    ): Media3Route = Media3Route.TwoInput

    override fun limit(
      sdkInt: Int,
      grade: RouteGrade,
      target: PreviewTargetKind?,
      surfacelessGl: () -> Boolean,
    ): String? = media3RouteLimit(sdkInt, grade, target, surfacelessGl)

    override fun refusal(
      sdkInt: Int,
      grade: RouteGrade,
      target: PreviewTargetKind?,
      drawsTwoPictures: Boolean,
      surfacelessGl: () -> Boolean,
    ): String? = media3RouteLimit(sdkInt, grade, target, surfacelessGl)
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
