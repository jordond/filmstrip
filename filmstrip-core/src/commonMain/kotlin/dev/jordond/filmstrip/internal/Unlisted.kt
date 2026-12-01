package dev.jordond.filmstrip.internal

import dev.jordond.filmstrip.InternalFilmstripApi

/**
 * The branch a library `when` takes for the hidden `Unlisted` arm of an open set.
 *
 * No `Unlisted` value is ever built, so reaching this means a value came from outside filmstrip's own declarations.
 */
@InternalFilmstripApi
public fun unlisted(): Nothing = error("An Unlisted arm is never constructed.")
