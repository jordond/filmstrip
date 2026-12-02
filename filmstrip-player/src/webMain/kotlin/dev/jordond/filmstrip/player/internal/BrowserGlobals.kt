@file:OptIn(ExperimentalWasmJsInterop::class)

package dev.jordond.filmstrip.player.internal

import kotlin.js.ExperimentalWasmJsInterop
import kotlin.js.JsAny

internal external fun requestAnimationFrame(callback: () -> Unit): Int

internal external fun cancelAnimationFrame(handle: Int)

internal external interface Performance : JsAny {
  fun now(): Double
}

internal external val performance: Performance

internal external interface PageDocument : JsAny {
  val hidden: Boolean

  fun addEventListener(
    type: String,
    listener: () -> Unit,
  )

  fun removeEventListener(
    type: String,
    listener: () -> Unit,
  )
}

internal external val document: PageDocument
