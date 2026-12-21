package dev.jordond.filmstrip

/**
 * Whether this throwable was thrown by JavaScript rather than by Kotlin code.
 *
 * A catch around a browser or library call uses it to keep the JavaScript failure and let a Kotlin exception through.
 * On wasmJs a JavaScript error arrives as a `JsException`. On js it arrives as a throwable that is neither a Kotlin
 * `Exception` nor a Kotlin `Error`, since Kotlin/JS gives a JavaScript error no type of its own.
 */
@InternalFilmstripApi
public expect fun Throwable.isJsForeignFailure(): Boolean
