package dev.jordond.filmstrip.media3.internal.route

import androidx.media3.common.util.GlUtil
import dev.jordond.filmstrip.InternalFilmstripApi
import dev.jordond.filmstrip.media.HdrTransfer

/**
 * The refusal for a plan that draws two pictures from clips at once, a mix of two clips or a layer, on API levels
 * below [FRAME_PROCESSOR_MIN_SDK], where media3 draws one video input per frame.
 */
@InternalFilmstripApi
public val MEDIA3_ONE_VIDEO_INPUT: String =
  "Media3 below API $FRAME_PROCESSOR_MIN_SDK draws one video input per frame, so it cannot draw two pictures from " +
    "clips at once, a mix of two clips or a layer over the primary track. Dissolve into a colour, set the layer's " +
    "content to Audio, or export with a backend that draws two clips at once."

internal val MEDIA3_TWO_LANE_MIN_SDK: Int = 29

internal val MEDIA3_API_28_LANE_MATCH: String =
  "Media3 below API $MEDIA3_TWO_LANE_MIN_SDK pairs a second video with its first frame at or after the other " +
    "picture's time, and a held picture lands a microsecond late on every third frame at 30 fps, so that video " +
    "skips frames. It cannot draw two pictures from clips at once on this device, a mix of two clips or a layer " +
    "over the primary track. Dissolve into a colour, set the layer's content to Audio, or export with a backend " +
    "that draws two clips at once."

/**
 * The refusal for a plan that draws two pictures from clips at once, a mix of two clips or a layer, where the media3
 * backend is on its default pipeline and the device could run the frame processor.
 */
@InternalFilmstripApi
public val MEDIA3_SINGLE_INPUT_PIPELINE: String =
  "Media3's default pipeline draws one video input per frame, so it cannot draw two pictures from clips at once, a " +
    "mix of two clips or a layer over the primary track. Opt in to the experimental frame processor with " +
    "media3Backend(Media3Config(pipeline = Media3Pipeline.FrameProcessor)), dissolve into a colour, set the " +
    "layer's content to Audio, or export with a backend that draws two clips at once."

/**
 * The refusal for a plan that draws two pictures from clips at once and keeps a PQ grade, on every API level.
 */
@InternalFilmstripApi
public val MEDIA3_PQ_ONE_VIDEO_INPUT: String =
  "Media3's frame processor does not keep a PQ grade, so with PQ kept media3 draws one video input per frame and " +
    "cannot draw two pictures from clips at once, a mix of two clips or a layer over the primary track. Export to " +
    "SDR or HLG, dissolve into a colour, set the layer's content to Audio, or export with a backend that draws two " +
    "clips at once."

/**
 * The refusal for a plan that draws two pictures from clips at once and keeps an HLG grade, on a device whose GL
 * context cannot run without a surface.
 */
@InternalFilmstripApi
public val MEDIA3_HDR_NEEDS_SURFACELESS_GL: String =
  "Media3's frame processor keeps an HDR grade only where the device's GL context runs without a surface " +
    "(EGL_KHR_surfaceless_context), and this device's cannot. With HLG kept media3 draws one video input per frame " +
    "and cannot draw two pictures from clips at once, a mix of two clips or a layer over the primary track. Export " +
    "to SDR, dissolve into a colour, set the layer's content to Audio, or export with a backend that draws two " +
    "clips at once."

/**
 * The refusal for a preview drawn into a `TextureView` of a plan that draws two pictures from clips at once, on every
 * API level.
 */
@InternalFilmstripApi
public val MEDIA3_TEXTURE_VIEW_ONE_VIDEO_INPUT: String =
  "Media3's frame processor does not draw into a TextureView, so a preview there draws one video input per frame " +
    "and cannot draw two pictures from clips at once, a mix of two clips or a layer over the primary track. Attach " +
    "a SurfaceView to preview this composition."

/**
 * The refusal for a preview drawn into a `Surface` the caller owns of a plan that draws two pictures from clips at
 * once, on every API level.
 */
@InternalFilmstripApi
public val MEDIA3_SURFACE_ONE_VIDEO_INPUT: String =
  "A bare Surface is not handed to Media3's frame processor, so a preview there draws one video input per frame " +
    "and cannot draw two pictures from clips at once, a mix of two clips or a layer over the primary track. Attach " +
    "a SurfaceView to preview this composition."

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
    target == PreviewTargetKind.Surface -> {
      MEDIA3_SURFACE_ONE_VIDEO_INPUT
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

internal fun routeGradeOf(transfer: HdrTransfer?): RouteGrade =
  when (transfer) {
    null -> RouteGrade.Sdr
    HdrTransfer.Hlg -> RouteGrade.KeptHlg
    HdrTransfer.Pq -> RouteGrade.KeptPq
  }
