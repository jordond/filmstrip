@file:OptIn(ExperimentalWasmJsInterop::class)

package dev.jordond.filmstrip.effects.overlay

import dev.jordond.filmstrip.media.ArrayBuffer
import kotlin.js.ExperimentalWasmJsInterop
import kotlin.js.JsAny
import kotlin.js.Promise

internal const val CONTEXT_2D: String = "2d"

internal external class OffscreenCanvas(
  width: Int,
  height: Int,
) : JsAny {
  var width: Int

  var height: Int

  fun getContext(contextId: String): OverlayContext2D?
}

internal external interface OverlayContext2D : JsAny {
  val canvas: OffscreenCanvas

  var font: String

  var fillStyle: String

  var textBaseline: String

  fun measureText(text: String): TextMetrics

  fun fillText(
    text: String,
    x: Double,
    y: Double,
  )

  fun fillRect(
    x: Double,
    y: Double,
    width: Double,
    height: Double,
  )

  fun translate(
    x: Double,
    y: Double,
  )

  fun drawImage(
    image: JsAny,
    x: Double,
    y: Double,
  )

  fun getImageData(
    x: Int,
    y: Int,
    width: Int,
    height: Int,
  ): OverlayImageData
}

internal external interface OverlayImageData : JsAny {
  val data: OverlayImageBytes
}

internal external interface OverlayImageBytes : JsAny {
  val buffer: ArrayBuffer
}

internal external interface TextMetrics : JsAny {
  val width: Double

  val actualBoundingBoxLeft: Double

  val actualBoundingBoxRight: Double

  val actualBoundingBoxAscent: Double

  val actualBoundingBoxDescent: Double

  val fontBoundingBoxAscent: Double

  val fontBoundingBoxDescent: Double
}

internal external object JSON {
  fun <T : JsAny> parse(text: String): T
}

internal external interface FetchOptions : JsAny {
  var signal: JsAny
}

internal external class AbortController : JsAny {
  val signal: JsAny

  fun abort()
}

internal external interface FontFaceSet : JsAny {
  fun load(font: String): Promise<JsAny?>
}

internal external interface FontScope : JsAny {
  val fonts: FontFaceSet?

  val document: FontScope?
}

internal external val globalThis: FontScope
