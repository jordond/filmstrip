@file:OptIn(ExperimentalWasmJsInterop::class)

package dev.jordond.filmstrip.media

import dev.jordond.filmstrip.InternalFilmstripApi

internal actual fun imageDataOf(
  pixels: ByteArray,
  width: Int,
  height: Int,
): ImageData {
  val view = pixels
  return js("new ImageData(new Uint8ClampedArray(view.buffer, view.byteOffset, view.length), width, height)")
    .unsafeCast<ImageData>()
}

internal actual fun blobOptions(
  type: String,
  quality: Double,
): JsAny = js("({ type: type, quality: quality })").unsafeCast<JsAny>()

@InternalFilmstripApi
public actual fun blobOf(
  bytes: ByteArray,
  type: String,
): Blob {
  val view = bytes
  return js("new Blob([new Uint8Array(view.buffer, view.byteOffset, view.length)], { type: type })")
    .unsafeCast<Blob>()
}

@InternalFilmstripApi
public actual fun ArrayBuffer.toByteArray(): ByteArray {
  val buffer = this
  return js("new Int8Array(buffer.slice(0))").unsafeCast<ByteArray>()
}
