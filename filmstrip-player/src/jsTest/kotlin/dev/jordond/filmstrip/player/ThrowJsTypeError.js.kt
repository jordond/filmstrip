package dev.jordond.filmstrip.player

internal actual fun throwJsTypeError() {
  js("throw new TypeError('foreign')")
}
