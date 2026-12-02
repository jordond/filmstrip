@file:OptIn(ExperimentalWasmJsInterop::class)

package dev.jordond.filmstrip.webcodecs.internal

import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.webcodecs.internal.interop.JsOptions
import dev.jordond.filmstrip.webcodecs.internal.interop.VideoSample
import dev.jordond.filmstrip.webcodecs.internal.interop.toUint8Array
import kotlin.js.ExperimentalWasmJsInterop

internal fun solidSample(solid: MediaSource.Solid): VideoSample {
  val argb = solid.color
  val pixel =
    byteArrayOf(
      (argb shr RED_SHIFT).toByte(),
      (argb shr GREEN_SHIFT).toByte(),
      argb.toByte(),
      (argb ushr ALPHA_SHIFT).toByte(),
    )
  return VideoSample(
    pixel.toUint8Array(),
    JsOptions()
      .put("format", "RGBA")
      .put("codedWidth", 1)
      .put("codedHeight", 1)
      .put("timestamp", 0.0)
      .build(),
  )
}

internal val MediaSource.Solid.opacity: Float
  get() = (color ushr ALPHA_SHIFT) / OPAQUE_ALPHA

private const val OPAQUE_ALPHA = 255f
private const val RED_SHIFT = 16
private const val GREEN_SHIFT = 8
private const val ALPHA_SHIFT = 24
