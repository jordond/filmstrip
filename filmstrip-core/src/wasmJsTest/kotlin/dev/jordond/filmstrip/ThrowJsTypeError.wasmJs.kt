package dev.jordond.filmstrip

private fun typeError(): Unit = js("{ throw new TypeError('foreign'); }")

internal actual fun throwJsTypeError() {
  typeError()
}
