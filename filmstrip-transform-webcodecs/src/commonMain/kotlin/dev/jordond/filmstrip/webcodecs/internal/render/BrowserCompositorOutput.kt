@file:OptIn(ExperimentalWasmJsInterop::class)

package dev.jordond.filmstrip.webcodecs.internal.render

import dev.jordond.filmstrip.webcodecs.internal.MICROS_PER_SECOND
import dev.jordond.filmstrip.webcodecs.internal.TEN_BIT_FORMAT
import dev.jordond.filmstrip.webcodecs.internal.interop.JsOptions
import dev.jordond.filmstrip.webcodecs.internal.interop.VideoSample

internal fun BrowserCompositor.snapshot(
  timestampUs: Double,
  durationUs: Double,
): VideoSample {
  val pass = hdr ?: return canvasSample(timestampUs, durationUs)
  return VideoSample(
    pass.pack(gl, program),
    JsOptions()
      .put("format", TEN_BIT_FORMAT)
      .put("codedWidth", width)
      .put("codedHeight", height)
      .put("layout", pass.layout)
      .put("colorSpace", pass.colorSpace)
      .put("timestamp", timestampUs / MICROS_PER_SECOND)
      .put("duration", durationUs / MICROS_PER_SECOND)
      .build(),
  )
}

internal fun BrowserCompositor.tenBitCodes(): ShortArray? = hdr?.codes(gl, program)

internal fun BrowserCompositor.present(
  timestampUs: Double,
  durationUs: Double,
): VideoSample {
  hdr?.present(gl, program)
  return canvasSample(timestampUs, durationUs)
}

private fun BrowserCompositor.canvasSample(
  timestampUs: Double,
  durationUs: Double,
): VideoSample =
  VideoSample(
    canvas,
    JsOptions()
      .put("timestamp", timestampUs / MICROS_PER_SECOND)
      .put("duration", durationUs / MICROS_PER_SECOND)
      .build(),
  )
