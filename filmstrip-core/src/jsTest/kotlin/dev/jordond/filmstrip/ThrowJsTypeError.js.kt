package dev.jordond.filmstrip

internal actual fun throwJsTypeError() {
  js("throw new TypeError('foreign')")
}
