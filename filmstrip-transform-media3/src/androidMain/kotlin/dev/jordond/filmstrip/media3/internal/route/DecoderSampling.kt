package dev.jordond.filmstrip.media3.internal.route

import android.content.Context
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.ColorInfo
import androidx.media3.common.Effect
import androidx.media3.common.util.ExperimentalApi
import androidx.media3.common.video.FrameProcessor
import androidx.media3.effect.DefaultGlFrameProcessor
import androidx.media3.effect.DefaultShaderProgram
import androidx.media3.effect.DefaultVideoFrameProcessor
import androidx.media3.effect.GlEffect
import androidx.media3.effect.GlShaderProgram
import androidx.media3.effect.decoderSampledFrameProcessors
import androidx.media3.effect.itemDrainedFrameProcessors
import dev.jordond.filmstrip.InternalFilmstripApi
import dev.jordond.filmstrip.media.HdrTransfer
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedComposition
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedHdr

/**
 * The grade this plan settled on, as [media3RouteOf] and the frame processors of the route read it.
 *
 * A kept grade with no transfer is SDR.
 */
@InternalFilmstripApi
public val ResolvedComposition.routeGrade: RouteGrade
  get() =
    when (hdr) {
      ResolvedHdr.ToneMap -> {
        RouteGrade.ToneMapped
      }
      ResolvedHdr.Keep -> {
        when (hdrTransfer) {
          HdrTransfer.Pq -> RouteGrade.KeptPq
          HdrTransfer.Hlg -> RouteGrade.KeptHlg
          null -> RouteGrade.Sdr
        }
      }
    }

/**
 * The frame processors the route draws [grade] with, sampling each decoded picture at nearest the way the single input
 * graph does.
 *
 * An export and a preview of one plan both draw through these.
 */
@InternalFilmstripApi
@OptIn(markerClass = [ExperimentalApi::class])
public fun decoderSampledProcessors(
  context: Context,
  grade: RouteGrade,
): FrameProcessor.Factory = decoderSampledFrameProcessors(context, workingColorSpaceOf(grade))

@OptIn(markerClass = [ExperimentalApi::class])
internal fun exportProcessors(
  context: Context,
  grade: RouteGrade,
): FrameProcessor.Factory = itemDrainedFrameProcessors(context, workingColorSpaceOf(grade))

@OptIn(markerClass = [ExperimentalApi::class])
internal fun workingColorSpaceOf(grade: RouteGrade): ColorInfo? =
  when (grade) {
    RouteGrade.ToneMapped -> DefaultGlFrameProcessor.BT709_SRGB
    RouteGrade.KeptHlg -> DefaultGlFrameProcessor.BT2020_HLG
    RouteGrade.Sdr, RouteGrade.KeptPq -> null
  }

internal fun signalPassesOf(grade: RouteGrade): List<Effect> =
  when (grade) {
    RouteGrade.KeptHlg -> listOf(HlgSignalPass)
    RouteGrade.Sdr, RouteGrade.KeptPq, RouteGrade.ToneMapped -> emptyList()
  }

internal object HlgSignalPass : GlEffect {
  private val signal =
    ColorInfo
      .Builder()
      .setColorSpace(C.COLOR_SPACE_BT2020)
      .setColorRange(C.COLOR_RANGE_LIMITED)
      .setColorTransfer(C.COLOR_TRANSFER_HLG)
      .build()

  override fun toGlShaderProgram(
    context: Context,
    useHdr: Boolean,
  ): GlShaderProgram =
    DefaultShaderProgram.createApplyingOetf(
      context,
      emptyList(),
      emptyList(),
      signal,
      DefaultVideoFrameProcessor.WORKING_COLOR_SPACE_DEFAULT,
    )
}
