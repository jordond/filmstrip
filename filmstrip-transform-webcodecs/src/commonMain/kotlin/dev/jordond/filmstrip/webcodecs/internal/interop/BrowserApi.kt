@file:OptIn(ExperimentalWasmJsInterop::class)

package dev.jordond.filmstrip.webcodecs.internal.interop

import kotlin.js.ExperimentalWasmJsInterop
import kotlin.js.JsAny
import kotlin.js.JsArray
import kotlin.js.Promise

internal external class ArrayBuffer(
  length: Int,
) : JsAny {
  val byteLength: Int
}

internal external class Uint8Array : JsAny {
  constructor(length: Int)

  constructor(buffer: ArrayBuffer)

  val length: Int

  fun at(index: Int): Int

  fun subarray(
    begin: Int,
    end: Int,
  ): Uint8Array
}

internal external fun fetch(
  input: String,
  init: JsAny,
): Promise<Response>

internal external interface Response : JsAny {
  val status: Int

  fun arrayBuffer(): Promise<ArrayBuffer>
}

internal external class Uint16Array(
  buffer: ArrayBuffer,
  byteOffset: Int,
  length: Int,
) : JsAny {
  val length: Int

  fun at(index: Int): Int
}

internal external class Float32Array(
  length: Int,
) : JsAny {
  val length: Int

  fun at(index: Int): Float
}

internal external interface VideoFrame : JsAny {
  val colorSpace: VideoColorSpace

  fun close()
}

internal external interface VideoColorSpace : JsAny {
  val primaries: JsString?
  val fullRange: JsAny?
}

internal external interface PlaneLayout : JsAny {
  val offset: Int

  val stride: Int
}

internal external object VideoDecoder : JsAny {
  fun isConfigSupported(config: JsAny): Promise<DecoderSupport>
}

internal external interface DecoderSupport : JsAny {
  val supported: Boolean
}

internal external class Blob(
  parts: JsArray<JsAny>,
  options: JsAny,
) : JsAny

internal external object Date : JsAny {
  fun now(): Double
}

internal external object VideoEncoder : JsAny {
  fun isConfigSupported(config: JsAny): Promise<EncoderSupport>
}

internal external object AudioEncoder : JsAny {
  fun isConfigSupported(config: JsAny): Promise<EncoderSupport>
}

internal external interface EncoderSupport : JsAny {
  val supported: Boolean
}
