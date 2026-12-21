package dev.jordond.filmstrip.player

import dev.jordond.filmstrip.FilmstripBuilder
import dev.jordond.filmstrip.FilmstripComponents
import dev.jordond.filmstrip.thumbnail.ThumbnailRequest
import dev.jordond.filmstrip.thumbnail.ThumbnailSource

internal open class PlatformPlayback(
  val createPlayerEngine: (PlayerConfig, FilmstripComponents) -> PlayerEngine?,
  val createThumbnailSource: (ThumbnailRequest, FilmstripComponents) -> ThumbnailSource?,
)

internal expect fun platformPlayback(builder: FilmstripBuilder): PlatformPlayback
