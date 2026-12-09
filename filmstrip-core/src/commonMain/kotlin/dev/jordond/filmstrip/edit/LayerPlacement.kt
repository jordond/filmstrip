package dev.jordond.filmstrip.edit

import androidx.compose.runtime.Immutable
import dev.drewhamilton.poko.Poko
import dev.jordond.filmstrip.FilmstripBuilder
import dev.jordond.filmstrip.VideoPipeline
import dev.jordond.filmstrip.geometry.NormalizedRect

/**
 * Where a layer track draws on the output frame, and how strongly.
 *
 * The layer's clips fit into [rect] the way a primary clip fits the frame, so bars a clip leaves inside the rect are
 * transparent and a crop is clipped to it. The layer is then mixed over the tracks beneath it at [opacity].
 *
 * Android draws a video layer only on [VideoPipeline.MultiInput], which [FilmstripBuilder.videoPipeline] opts in to.
 *
 * @property rect The part of the output frame the layer covers, inside the frame with positive area.
 * @property opacity How much of the layer shows over what is beneath it, from 0, nothing, to 1, all of it.
 * @throws IllegalArgumentException when [rect] is not [NormalizedRect.isValid] or [opacity] is outside 0 to 1.
 */
@Immutable
@Poko
public class LayerPlacement(
  public val rect: NormalizedRect,
  public val opacity: Float = 1f,
) {
  init {
    require(rect.isValid) { "A layer covers part of the frame with positive area, got $rect." }
    require(opacity in 0f..1f) { "A layer's opacity is between 0 and 1, got $opacity." }
  }

  /**
   * A copy covering a different part of the frame.
   */
  public fun withRect(rect: NormalizedRect): LayerPlacement = copy(rect = rect)

  /**
   * A copy drawn at a different opacity.
   */
  public fun withOpacity(opacity: Float): LayerPlacement = copy(opacity = opacity)

  private fun copy(
    rect: NormalizedRect = this.rect,
    opacity: Float = this.opacity,
  ): LayerPlacement = LayerPlacement(rect, opacity)
}
