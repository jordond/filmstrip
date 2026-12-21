package dev.jordond.filmstrip.effects.overlay

import dev.jordond.filmstrip.FilmstripError
import dev.jordond.filmstrip.geometry.Size

/**
 * Bakes composed overlay elements into the [ImageOverlay]s an export draws.
 *
 * The `ComposedOverlayState` of `filmstrip-compose` is the baker a stage fills. Code that exports depends on this
 * interface alone, so a test passes a lambda in its place.
 */
public fun interface OverlayBaker {
  /**
   * Bakes every element for a frame of [output].
   *
   * @param output The output frame the overlays are drawn on, in pixels. This is the export plan's output size.
   * @return The overlays in the order they are drawn, bottom first. An element with none of itself on the frame is
   * left out.
   * @throws OverlayBakeException When the baker knows why the overlays cannot be baked, such as a stage that is not on
   * screen.
   * @throws Exception When the bake fails any other way. The plan and export that take a baker report every exception
   * but a cancellation as a [FilmstripError.OverlayBakeFailed] carrying its message.
   */
  public suspend fun bake(output: Size): List<ImageOverlay>
}

/**
 * Thrown by an [OverlayBaker] that cannot bake and knows why.
 *
 * The plan and export that take a baker carry [reason] on the [FilmstripError.OverlayBakeFailed] they report.
 *
 * @property reason Why the bake could not run.
 * @param message A human-readable description of why the bake could not run.
 */
public class OverlayBakeException(
  public val reason: FilmstripError.OverlayBakeFailed.Reason,
  message: String,
) : IllegalStateException(message)
