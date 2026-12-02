package dev.jordond.filmstrip.player

import androidx.media3.common.ColorInfo
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.transformer.DefaultEncoderFactory
import androidx.media3.transformer.VideoEncoderSettings
import dev.jordond.filmstrip.edit.outputSlotOf
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.test.PREVIEW_PARITY_EXPORT_BITRATE
import kotlin.time.Duration

internal const val MEASURED_ENCODER = "c2.android.avc.encoder"

internal const val OMX_ENCODER = "OMX.google.h264.encoder"

internal val exportVideoEncoder: String by lazy {
  val format =
    Format
      .Builder()
      .setSampleMimeType(MimeTypes.VIDEO_H264)
      .setWidth(FIXTURE_FRAME.width)
      .setHeight(FIXTURE_FRAME.height)
      .setFrameRate(FIXTURE_FRAME_RATE.toFloat())
      .setColorInfo(ColorInfo.SDR_BT709_LIMITED)
      .build()
  val settings =
    VideoEncoderSettings
      .Builder()
      .setBitrate(PREVIEW_PARITY_EXPORT_BITRATE.bitsPerSecond.toInt())
      .build()
  val encoder =
    DefaultEncoderFactory
      .Builder(contractContext())
      .setRequestedVideoEncoderSettings(settings)
      .build()
      .createForVideoEncoding(format, null)
  try {
    encoder.name
  } finally {
    encoder.release()
  }
}

internal val onMeasuredEncoder: Boolean get() = exportVideoEncoder == MEASURED_ENCODER

internal val openingFrames: Long get() = if (onMeasuredEncoder) MEASURED_OPENING_FRAMES else Long.MAX_VALUE

internal fun isMeasuredOpeningSlot(
  slot: Long,
  cuts: List<Long> = emptyList(),
): Boolean {
  val bounds = surfaceBounds ?: return false
  val opens = if (bounds.opensAtCuts) listOf(0L) + cuts else listOf(0L)
  return opens.any { slot - it in 0 until bounds.openingFrames }
}

internal fun measuredCoarseSsim(slot: Long): Double? = surfaceBounds?.coarseSsim?.get(slot)

internal fun surfaceFloorsAt(
  slot: Long,
  cuts: List<Long>,
  settledPsnrDb: Double,
  settledSsim: Double,
): Pair<Double, Double> {
  if (isMeasuredOpeningSlot(slot, cuts)) {
    return minOf(SURFACE_OPENING_MIN_PSNR_DB, settledPsnrDb) to minOf(SURFACE_OPENING_MIN_SSIM, settledSsim)
  }
  val coarse = measuredCoarseSsim(slot) ?: return settledPsnrDb to settledSsim
  return settledPsnrDb to minOf(coarse - COARSE_SSIM_MARGIN, settledSsim)
}

internal fun encodedMinSsimAt(
  slot: Long,
  pastOpening: Double,
): Double = if (slot < openingFrames) minOf(OPENING_MIN_SSIM, pastOpening) else pastOpening

internal fun encodedMinSsimAtTime(
  at: Duration,
  pastOpening: Double,
): Double = encodedMinSsimAt(outputSlotOf(at, FrameRate.of(FIXTURE_FRAME_RATE)), pastOpening)

internal const val MEASURED_OPENING_FRAMES: Long = 7L

internal class SurfaceBounds(
  val openingFrames: Long,
  val opensAtCuts: Boolean,
  val coarseSsim: Map<Long, Double>,
)

private val surfaceBounds: SurfaceBounds? get() = SURFACE_BOUNDS[exportVideoEncoder]

private val MEASURED_SURFACE_BOUNDS =
  SurfaceBounds(MEASURED_OPENING_FRAMES, opensAtCuts = true, coarseSsim = mapOf(12L to 0.9773, 13L to 0.9589))

private val OMX_SURFACE_BOUNDS =
  SurfaceBounds(openingFrames = 6L, opensAtCuts = false, coarseSsim = mapOf(12L to 0.9720, 13L to 0.9675))

private val SURFACE_BOUNDS = mapOf(MEASURED_ENCODER to MEASURED_SURFACE_BOUNDS, OMX_ENCODER to OMX_SURFACE_BOUNDS)

private const val COARSE_SSIM_MARGIN = 0.009

private const val OPENING_MIN_SSIM = 0.95

internal const val SURFACE_OPENING_MIN_PSNR_DB = 30.0
private const val SURFACE_OPENING_MIN_SSIM = 0.94
