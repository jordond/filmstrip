package dev.jordond.filmstrip

@InternalFilmstripApi
public actual fun Throwable.isJsForeignFailure(): Boolean = this !is Exception && this !is Error
