package dev.jordond.filmstrip.internal

import dev.jordond.filmstrip.FilmstripRegistrar

internal expect fun platformRegistrars(): List<FilmstripRegistrar>
