@file:OptIn(ExperimentalWasmJsInterop::class)

package dev.jordond.filmstrip.media

import dev.jordond.filmstrip.InternalFilmstripApi
import kotlin.js.ExperimentalWasmJsInterop
import kotlin.js.JsAny
import kotlin.js.Promise

internal external class OffscreenCanvas(
  width: Int,
  height: Int,
) : JsAny {
  val width: Int

  val height: Int

  fun getContext(contextId: String): CanvasContext2D?

  fun convertToBlob(options: JsAny): Promise<Blob>
}

internal external interface CanvasContext2D : JsAny {
  fun putImageData(
    data: ImageData,
    dx: Int,
    dy: Int,
  )

  fun drawImage(
    image: JsAny,
    dx: Int,
    dy: Int,
    dw: Int,
    dh: Int,
  )

  fun getImageData(
    sx: Int,
    sy: Int,
    sw: Int,
    sh: Int,
  ): ImageData
}

internal external interface ImageData : JsAny

/**
 * Raw bytes owned by JavaScript, as a blob or a fetch hands them back.
 *
 * Read them into Kotlin with [toByteArray]. The WebCodecs backend declares the same global again as a
 * class it can construct, since it allocates buffers for `VideoFrame.copyTo` and this only reads them.
 */
@InternalFilmstripApi
public external interface ArrayBuffer : JsAny {
  public val byteLength: Int
}

/**
 * Bytes held by the browser under a media type, which an encoded still is handed over or downloaded
 * as and a picture is decoded from.
 */
@InternalFilmstripApi
public external interface Blob : JsAny {
  public val type: String

  public val size: Double

  public fun arrayBuffer(): Promise<ArrayBuffer>

  public fun slice(
    start: Double,
    end: Double,
  ): Blob
}

/**
 * Object URL minting. A URL outlives the page's reference to the blob, so whoever mints one owns
 * revoking it.
 */
@InternalFilmstripApi
public external object URL : JsAny {
  public fun createObjectURL(obj: JsAny): String

  public fun revokeObjectURL(url: String)
}

internal external interface HtmlAnchor : JsAny {
  var href: String

  var download: String

  fun click()

  fun remove()
}

internal external interface HtmlDocument : JsAny {
  val body: HtmlBody

  fun createElement(tagName: String): HtmlAnchor
}

internal external interface HtmlBody : JsAny {
  fun appendChild(child: JsAny): JsAny
}

internal external val document: HtmlDocument

internal external fun setTimeout(
  handler: () -> Unit,
  timeout: Int,
): Int

/**
 * Saves [blob], a JavaScript `Blob`, under [filename] through a download anchor.
 *
 * The URL is revoked on the next task, since the browser has taken its own reference to the blob by
 * the time the click dispatch returns.
 */
@InternalFilmstripApi
public fun downloadBlob(
  blob: JsAny,
  filename: String,
) {
  val url = URL.createObjectURL(blob)
  val anchor = document.createElement("a")
  anchor.href = url
  anchor.download = filename
  document.body.appendChild(anchor)
  anchor.click()
  anchor.remove()
  setTimeout({ URL.revokeObjectURL(url) }, 0)
}

internal expect fun imageDataOf(
  pixels: ByteArray,
  width: Int,
  height: Int,
): ImageData

internal expect fun blobOptions(
  type: String,
  quality: Double,
): JsAny

/**
 * Wraps encoded bytes in a blob of [type], for an object URL, a download or a decode.
 *
 * On js the blob is built over the array's own buffer, and on wasm the bytes are copied across.
 */
@InternalFilmstripApi
public expect fun blobOf(
  bytes: ByteArray,
  type: String,
): Blob

/**
 * Copies the bytes of this buffer out of the JavaScript heap into a new array.
 *
 * On wasm the bytes cross the heap boundary in chunks rather than one call per byte, so a picture of
 * a few megabytes copies in a few hundred calls.
 */
@InternalFilmstripApi
public expect fun ArrayBuffer.toByteArray(): ByteArray
