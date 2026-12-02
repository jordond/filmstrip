package dev.jordond.filmstrip.effects.overlay

import dev.jordond.filmstrip.FilmstripError
import dev.jordond.filmstrip.color.PictureColor
import dev.jordond.filmstrip.effect.Degradation
import dev.jordond.filmstrip.geometry.Size

internal class StoredPicture(
  val samples: StoredSamples,
  val size: Size,
  val color: PictureColor?,
  val limits: List<Degradation> = emptyList(),
)

internal sealed interface StoredRead {
  class Read(
    val picture: StoredPicture,
  ) : StoredRead

  class Undecoded(
    val reason: String,
  ) : StoredRead

  class Expired(
    val timedOut: FilmstripError.TimedOut,
  ) : StoredRead

  class Undrawn(
    val reason: String,
  ) : StoredRead

  data object Unread : StoredRead

  data object Unseen : StoredRead
}
