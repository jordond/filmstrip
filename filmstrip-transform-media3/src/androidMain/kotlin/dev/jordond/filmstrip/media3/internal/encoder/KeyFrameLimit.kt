package dev.jordond.filmstrip.media3.internal.encoder

import dev.jordond.filmstrip.export.Adjustment
import dev.jordond.filmstrip.export.AdjustmentKind
import dev.jordond.filmstrip.export.ExportPath

internal fun keyFrameReport(
  path: ExportPath,
  encoder: String?,
  spacing: Int?,
): Adjustment? {
  if (path == ExportPath.Copy || encoder != OMX_H264_ENCODER || spacing == null || spacing >= OMX_IDR_SPACING) {
    return null
  }
  return Adjustment(
    kind = AdjustmentKind.KeyFrameIntervalClamped,
    requested = "every $spacing frames",
    resolved = "every $OMX_IDR_SPACING frames",
    message =
      "This export ran on $OMX_H264_ENCODER, which writes a sync sample only every $OMX_IDR_SPACING frames " +
        "whatever spacing it is asked for, so the file holds one every $OMX_IDR_SPACING frames and not every " +
        "$spacing.",
  )
}

internal const val OMX_H264_ENCODER = "OMX.google.h264.encoder"

internal const val OMX_IDR_SPACING = 1000
