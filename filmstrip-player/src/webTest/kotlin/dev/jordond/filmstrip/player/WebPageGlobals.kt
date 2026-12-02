@file:OptIn(ExperimentalWasmJsInterop::class)

package dev.jordond.filmstrip.player

import io.kotest.matchers.shouldBe
import kotlin.js.ExperimentalWasmJsInterop
import kotlin.js.JsAny

internal inline fun withoutGlobals(
  vararg names: String,
  body: () -> Unit,
) {
  val taken = names.filter { Reflect.has(globalThis, it) }.associateWith { Reflect.get(globalThis, it) }
  try {
    names.forEach { Reflect.deleteProperty(globalThis, it) shouldBe true }
    body()
  } finally {
    taken.forEach { (name, global) -> Reflect.set(globalThis, name, global) }
  }
}

internal external val globalThis: JsAny

internal external object Reflect {
  fun has(
    target: JsAny,
    key: String,
  ): Boolean

  fun get(
    target: JsAny,
    key: String,
  ): JsAny?

  fun set(
    target: JsAny,
    key: String,
    value: JsAny?,
  ): Boolean

  fun deleteProperty(
    target: JsAny,
    key: String,
  ): Boolean
}
