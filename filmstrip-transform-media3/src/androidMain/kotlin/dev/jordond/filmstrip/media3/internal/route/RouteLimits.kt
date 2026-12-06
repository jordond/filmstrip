package dev.jordond.filmstrip.media3.internal.route

import androidx.media3.common.util.GlUtil
import dev.jordond.filmstrip.InternalFilmstripApi

/**
 * The refusal for a transition between two clips where media3 draws one video input per frame, on API levels below
 * [FRAME_PROCESSOR_MIN_SDK] and wherever a test forces the single input route.
 */
@InternalFilmstripApi
public val MEDIA3_ONE_VIDEO_INPUT: String =
  "Media3 below API $FRAME_PROCESSOR_MIN_SDK draws one video input per frame, so it cannot mix two pictures that " +
    "both come from clips. Dissolve into a colour, or export with a backend that mixes two clips."

/**
 * The refusal for a transition between two clips on a plan that keeps a PQ grade, on every API level.
 */
@InternalFilmstripApi
public val MEDIA3_PQ_ONE_VIDEO_INPUT: String =
  "Media3's frame processor does not keep a PQ grade, so with PQ kept media3 draws one video input per frame and " +
    "cannot mix two pictures that both come from clips. Export to SDR or HLG, dissolve into a colour, or export " +
    "with a backend that mixes two clips."

/**
 * The refusal for a transition between two clips on a plan that keeps an HLG grade, on a device whose GL context
 * cannot run without a surface.
 */
@InternalFilmstripApi
public val MEDIA3_HDR_NEEDS_SURFACELESS_GL: String =
  "Media3's frame processor keeps an HDR grade only where the device's GL context runs without a surface " +
    "(EGL_KHR_surfaceless_context), and this device's cannot. With HLG kept media3 draws one video input per frame " +
    "and cannot mix two pictures that both come from clips. Export to SDR, dissolve into a colour, or export with " +
    "a backend that mixes two clips."

/**
 * The refusal for a preview drawn into a `TextureView` of a plan that mixes two clips, on every API level.
 */
@InternalFilmstripApi
public val MEDIA3_TEXTURE_VIEW_ONE_VIDEO_INPUT: String =
  "Media3's frame processor does not draw into a TextureView, so a preview there draws one video input per frame " +
    "and cannot mix two pictures that both come from clips. Attach a SurfaceView to preview this composition."

/**
 * The refusal for a preview drawn into a bare `Surface` of a plan that mixes two clips, below
 * [FRAME_PROCESSOR_BARE_SURFACE_MIN_SDK].
 */
@InternalFilmstripApi
public val MEDIA3_BARE_SURFACE_ONE_VIDEO_INPUT: String =
  "Media3's frame processor draws into a bare Surface from API $FRAME_PROCESSOR_BARE_SURFACE_MIN_SDK, so a preview " +
    "there draws one video input per frame and cannot mix two pictures that both come from clips. Attach a " +
    "SurfaceView to preview this composition."

/**
 * Names what keeps a plan off the frame processor route on a device, or null when the plan takes it.
 *
 * [media3RouteOf] picks the route from this, so a plan is on [Media3Route.Single] exactly when this names a limit.
 *
 * @param sdkInt The device API level.
 * @param grade The grade the plan settled on.
 * @param target The preview target kind, or null for an export.
 * @param surfacelessGl Reads whether the device's GL context runs without a surface, as [deviceGlIsSurfaceless] does.
 * Called only for a kept HLG grade from [FRAME_PROCESSOR_MIN_SDK].
 */
@InternalFilmstripApi
public fun media3RouteLimit(
  sdkInt: Int,
  grade: RouteGrade,
  target: PreviewTargetKind?,
  surfacelessGl: () -> Boolean,
): String? =
  when {
    sdkInt < FRAME_PROCESSOR_MIN_SDK -> {
      MEDIA3_ONE_VIDEO_INPUT
    }
    grade == RouteGrade.KeptPq -> {
      MEDIA3_PQ_ONE_VIDEO_INPUT
    }
    grade == RouteGrade.KeptHlg && !surfacelessGl() -> {
      MEDIA3_HDR_NEEDS_SURFACELESS_GL
    }
    target == PreviewTargetKind.TextureView -> {
      MEDIA3_TEXTURE_VIEW_ONE_VIDEO_INPUT
    }
    target == PreviewTargetKind.BareSurface && sdkInt < FRAME_PROCESSOR_BARE_SURFACE_MIN_SDK -> {
      MEDIA3_BARE_SURFACE_ONE_VIDEO_INPUT
    }
    else -> {
      null
    }
  }

/**
 * Whether this device's GL context runs without a surface, read once per process.
 *
 * A device that cannot answer counts as one whose context needs a surface.
 */
@InternalFilmstripApi
public val deviceGlIsSurfaceless: Boolean by lazy {
  try {
    GlUtil.isSurfacelessContextExtensionSupported()
  } catch (unreadable: GlUtil.GlException) {
    false
  }
}
