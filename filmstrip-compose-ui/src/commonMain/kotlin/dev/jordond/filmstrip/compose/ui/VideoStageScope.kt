package dev.jordond.filmstrip.compose.ui

import androidx.compose.foundation.layout.BoxScope
import androidx.compose.runtime.Stable
import dev.jordond.filmstrip.FilmstripImplementation
import dev.jordond.filmstrip.compose.overlay.ComposedOverlayState
import dev.jordond.filmstrip.compose.ui.geometry.CropFrame

/**
 * What content drawn over a [VideoStage] is given.
 *
 * A [BoxScope], so an overlay places itself with `align` and `matchParentSize` the way it would in any box. [frame] is
 * the letterbox the stage already computed, which tells an overlay where the picture is.
 *
 * A `Row` or a `Column` opened inside the content shadows this scope, so chrome that reads [frame] or [aspect] from
 * inside one takes them as parameters.
 *
 * ```
 * VideoStage(player = player, outputAspect = outputAspect) {
 *   CropOverlay(rect = rect, onRectChange = { rect = it })
 *
 *   Text(
 *     text = "${(aspect * 100).roundToInt() / 100f}",
 *     modifier = Modifier.align(Alignment.BottomEnd),
 *   )
 * }
 * ```
 *
 * @property frame Where the video is drawn, in the stage's own coordinate space, and the mapping between that and a
 * normalized rectangle.
 * @property aspect Width over height of the frame the stage is showing, which is what a live preview reports while one
 * is running and the aspect the stage was given otherwise. Zero before either is known.
 * @property overlays The state the stage records its composed overlay elements for, which bakes them for an export.
 *
 * Implemented by filmstrip, never by a consumer, which [FilmstripImplementation] enforces.
 */
@Stable
@SubclassOptInRequired(FilmstripImplementation::class)
public interface VideoStageScope : BoxScope {
  public val frame: CropFrame

  public val aspect: Float

  public val overlays: ComposedOverlayState
}

@OptIn(FilmstripImplementation::class)
internal class VideoStageContent(
  boxScope: BoxScope,
  override val frame: CropFrame,
  override val aspect: Float,
  override val overlays: ComposedOverlayState,
) : VideoStageScope,
  BoxScope by boxScope
