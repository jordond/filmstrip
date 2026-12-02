package dev.jordond.filmstrip.player

import androidx.compose.runtime.Stable
import dev.jordond.filmstrip.FilmstripImplementation
import dev.jordond.filmstrip.edit.Composition

/**
 * Opens a [VideoPlayer] over a [Composition].
 *
 * The part of [dev.jordond.filmstrip.Filmstrip] that plays an edit. A preview surface takes one of
 * these, and a [dev.jordond.filmstrip.Filmstrip] is one.
 *
 * Implemented by filmstrip, never by a consumer, which [FilmstripImplementation] enforces.
 */
@Stable
@SubclassOptInRequired(FilmstripImplementation::class)
public interface PreviewFactory {
  /**
   * Opens a player over the same composition value that an export takes.
   *
   * Returns immediately. The composition loads asynchronously and progress is observable on the
   * player's own state. When no preview backend is registered, or a browser preview has no `webCodecsBackend()` to read
   * its source with, the returned player reports [PlaybackError.BackendMissing] rather than throwing.
   *
   * @param composition The edit to play.
   * @param config How the player should behave.
   * @return A player, which the caller owns and must close.
   */
  public fun preview(
    composition: Composition,
    config: PlayerConfig = PlayerConfig(),
  ): VideoPlayer
}
