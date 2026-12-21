package dev.jordond.filmstrip.media3.internal.route

import dev.jordond.filmstrip.InternalFilmstripApi

/**
 * How Media3 draws the pictures of a plan, through one decoded input or through the frame processor that holds two.
 */
@InternalFilmstripApi
public enum class Media3Route {
  /**
   * One video input per frame.
   */
  @InternalFilmstripApi
  Single,

  /**
   * The frame processor, which decodes both pictures a transition mixes.
   */
  @InternalFilmstripApi
  TwoInput,
}

/**
 * The grade a plan settled on, as the route pick reads it.
 */
@InternalFilmstripApi
public enum class RouteGrade {
  /**
   * SDR pictures.
   */
  @InternalFilmstripApi
  Sdr,

  /**
   * HDR kept as HLG.
   */
  @InternalFilmstripApi
  KeptHlg,

  /**
   * HDR kept as PQ.
   */
  @InternalFilmstripApi
  KeptPq,

  /**
   * HDR sources tone mapped to SDR.
   */
  @InternalFilmstripApi
  ToneMapped,
}

/**
 * The kind of surface a preview draws into.
 */
@InternalFilmstripApi
public enum class PreviewTargetKind {
  /**
   * A `SurfaceView`.
   *
   * The preview draws into the view's own surface and shows HDR as it is.
   */
  @InternalFilmstripApi
  SurfaceView,

  /**
   * A `TextureView`.
   *
   * The preview draws into a surface over the view's texture, which shows SDR only.
   */
  @InternalFilmstripApi
  TextureView,

  /**
   * A `Surface` the caller owns.
   *
   * The preview draws into it at a size the caller gives, which shows SDR only, and the caller releases it.
   */
  @InternalFilmstripApi
  Surface,
}

/**
 * The first API level where the frame processor route runs, for export and for a `SurfaceView` preview.
 */
@InternalFilmstripApi
public val FRAME_PROCESSOR_MIN_SDK: Int = 28

/**
 * Picks the route for a plan on a device.
 *
 * This is the one place the API level, the grade, the preview target kind and the GL context are read. A [target] of
 * null is an export. The plan takes [Media3Route.Single] exactly when [media3RouteLimit] names a limit.
 *
 * @param sdkInt The device API level.
 * @param grade The grade the plan settled on.
 * @param target The preview target kind, or null for an export.
 * @param surfacelessGl Reads whether the device's GL context runs without a surface, as [deviceGlIsSurfaceless] does.
 */
@InternalFilmstripApi
public fun media3RouteOf(
  sdkInt: Int,
  grade: RouteGrade,
  target: PreviewTargetKind?,
  surfacelessGl: () -> Boolean,
): Media3Route =
  if (media3RouteLimit(sdkInt, grade, target, surfacelessGl) == null) Media3Route.TwoInput else Media3Route.Single
