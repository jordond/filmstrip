@file:OptIn(ExperimentalWasmJsInterop::class)

package dev.jordond.filmstrip.webcodecs

import dev.jordond.filmstrip.webcodecs.internal.interop.JsOptions
import dev.jordond.filmstrip.webcodecs.internal.interop.MediabunnyIterator
import dev.jordond.filmstrip.webcodecs.internal.interop.MediabunnyStep
import kotlin.js.ExperimentalWasmJsInterop
import kotlin.js.JsAny
import kotlin.js.Promise
import kotlin.js.unsafeCast

internal expect fun <T : JsAny> stubIterator(
  next: () -> Promise<MediabunnyStep<T>>,
  close: () -> Promise<MediabunnyStep<T>>,
): MediabunnyIterator<T>

internal expect fun <T : JsAny> pendingStep(): Promise<MediabunnyStep<T>>

internal expect fun <T : JsAny> rejectedStep(message: String): Promise<MediabunnyStep<T>>

internal expect fun <T : JsAny> spyOnClose(
  sample: T,
  closed: (T) -> Unit,
): () -> Unit

internal fun <T : JsAny> resolvedStep(
  done: Boolean,
  value: T?,
): Promise<MediabunnyStep<T>> =
  Promise.resolve(
    JsOptions()
      .put("done", done)
      .put("value", value)
      .build()
      .unsafeCast<MediabunnyStep<T>>(),
  )
