package dev.jordond.filmstrip.compose.overlay

import androidx.compose.runtime.Immutable
import dev.drewhamilton.poko.Poko
import dev.jordond.filmstrip.edit.TimeRange
import dev.jordond.filmstrip.effects.overlay.ImageOverlay
import dev.jordond.filmstrip.effects.overlay.OverlayAnimation

/**
 * How a composed overlay element shows over the video, carried onto the [ImageOverlay] it is baked into.
 *
 * The live element on a stage and the baked overlay in the export both read this, so the element fades, appears and
 * moves the same way while editing and in the export.
 *
 * @property opacity Alpha applied to the element, in `0f..1f`.
 * @property visibleDuring When the element is visible, or null for the whole composition.
 * @property animation How the element is drawn at each frame of its run, or null to hold it still.
 * @throws IllegalArgumentException when [opacity] is outside `0f..1f`.
 */
@Poko
@Immutable
public class OverlayPresentation(
  public val opacity: Float = 1f,
  public val visibleDuring: TimeRange? = null,
  public val animation: OverlayAnimation? = null,
) {
  init {
    require(opacity in 0f..1f) { "An overlay's opacity must be in 0..1, but was $opacity." }
  }

  /**
   * A copy drawn at [opacity], with the same window and animation. The value must be in `0f..1f`.
   */
  public fun withOpacity(opacity: Float): OverlayPresentation = copy(opacity = opacity)

  /**
   * A copy visible only during [visibleDuring], or for the whole composition when null. The opacity and animation stay
   * the same.
   */
  public fun withVisibleDuring(visibleDuring: TimeRange?): OverlayPresentation = copy(visibleDuring = visibleDuring)

  /**
   * A copy drawn by [animation] at each frame of its run, or held still when null. The opacity and window stay the
   * same.
   */
  public fun withAnimation(animation: OverlayAnimation?): OverlayPresentation = copy(animation = animation)

  private fun copy(
    opacity: Float = this.opacity,
    visibleDuring: TimeRange? = this.visibleDuring,
    animation: OverlayAnimation? = this.animation,
  ): OverlayPresentation = OverlayPresentation(opacity, visibleDuring, animation)

  public companion object {
    /**
     * Fully opaque, visible for the whole composition and held still. This is what an element shows with when nothing
     * else is asked for.
     */
    public val Default: OverlayPresentation = OverlayPresentation()
  }
}
