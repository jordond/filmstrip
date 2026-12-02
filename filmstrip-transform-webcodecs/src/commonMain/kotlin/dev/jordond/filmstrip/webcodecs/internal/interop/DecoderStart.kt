@file:OptIn(ExperimentalWasmJsInterop::class)

package dev.jordond.filmstrip.webcodecs.internal.interop

import kotlin.js.ExperimentalWasmJsInterop
import kotlin.js.JsAny
import kotlin.js.JsBoolean
import kotlin.js.unsafeCast
import kotlin.time.Duration

internal enum class DecoderStart {
  Started,

  Refused,

  Expired,
}

internal suspend fun videoDecoderStarts(
  config: JsAny,
  deadline: Duration,
): DecoderStart {
  val decoder = openVideoDecoder(config) ?: return DecoderStart.Refused
  try {
    val flushed =
      settleWithin(flushVideoDecoder(decoder), deadline.inWholeMilliseconds.toDouble()) {
        closeVideoDecoder(decoder)
      }.await()
    return when (flushed?.let { it.unsafeCast<JsBoolean>().toBoolean() }) {
      true -> DecoderStart.Started
      false -> DecoderStart.Refused
      null -> DecoderStart.Expired
    }
  } finally {
    closeVideoDecoder(decoder)
  }
}
