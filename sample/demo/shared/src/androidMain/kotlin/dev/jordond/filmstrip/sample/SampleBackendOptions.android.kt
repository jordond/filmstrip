package dev.jordond.filmstrip.sample

import dev.jordond.filmstrip.ExperimentalFilmstripApi
import dev.jordond.filmstrip.FilmstripBuilder
import dev.jordond.filmstrip.media3.Media3Config
import dev.jordond.filmstrip.media3.Media3Pipeline
import dev.jordond.filmstrip.media3.media3Backend

@OptIn(ExperimentalFilmstripApi::class)
internal actual fun FilmstripBuilder.sampleBackendOptions() {
  media3Backend(Media3Config(pipeline = Media3Pipeline.FrameProcessor))
}
