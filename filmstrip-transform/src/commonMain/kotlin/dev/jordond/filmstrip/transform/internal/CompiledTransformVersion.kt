package dev.jordond.filmstrip.transform.internal

import dev.jordond.filmstrip.FilmstripBuild
import dev.jordond.filmstrip.InternalFilmstripApi

/**
 * The filmstrip version this build of `filmstrip-transform` was compiled against.
 *
 * The constant is copied into this module when it compiles, so a backend that calls this reads the transform it runs
 * with, not the one it was built against.
 *
 * @return The version text of this module's build.
 */
@InternalFilmstripApi
public fun compiledTransformVersion(): String = FilmstripBuild.COMPILED_VERSION
