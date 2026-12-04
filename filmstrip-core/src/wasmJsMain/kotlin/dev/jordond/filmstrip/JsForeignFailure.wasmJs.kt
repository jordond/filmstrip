package dev.jordond.filmstrip

@InternalFilmstripApi
public actual fun Throwable.isJsForeignFailure(): Boolean = this is JsException
