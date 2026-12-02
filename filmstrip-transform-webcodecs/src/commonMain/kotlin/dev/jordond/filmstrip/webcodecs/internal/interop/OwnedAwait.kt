@file:OptIn(ExperimentalWasmJsInterop::class)

package dev.jordond.filmstrip.webcodecs.internal.interop

import dev.jordond.filmstrip.webcodecs.internal.interop.await
import kotlinx.coroutines.CancellationException
import kotlin.js.ExperimentalWasmJsInterop
import kotlin.js.JsAny
import kotlin.js.Promise

internal suspend fun <T : JsAny?> Promise<T>.awaitOwned(release: (T) -> Unit): T =
  try {
    await()
  } catch (cancelled: CancellationException) {
    then<JsAny?>(
      {
        release(it)
        null
      },
      { null },
    )
    throw cancelled
  }
