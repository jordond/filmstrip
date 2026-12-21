package dev.jordond.filmstrip.effects.filters.film

import dev.jordond.filmstrip.effect.WebGlPass
import dev.jordond.filmstrip.effects.filters.internal.toWebGlSteps

internal fun filmPass(film: Film): WebGlPass =
  WebGlPass(Film.ID.value, FilmShader.steps(film).toWebGlSteps(mapOf(FilmShader.FLIP_V to floatArrayOf(1f))))
