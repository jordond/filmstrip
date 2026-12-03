package dev.jordond.filmstrip.geometry

import androidx.compose.runtime.Immutable
import dev.drewhamilton.poko.Poko
import dev.jordond.filmstrip.color.ArgbColor

/**
 * What fills the frame where no clip's pixels land.
 *
 * [Fit.Contain] can leave bars, a track that starts after the composition does leaves a gap before
 * it plays, and rounding can leave a frame a pixel short of an edge. This is what fills all three.
 */
@Immutable
public sealed interface Fill {
  /**
   * A flat color behind everything.
   *
   * @property color The colour. Alpha is ignored, since no output filmstrip writes carries an alpha channel.
   */
  @Immutable
  @Poko
  public class Solid(
    public val color: ArgbColor = ArgbColor.Black,
  ) : Fill

  /**
   * The clip's own frame, scaled to cover the output and blurred, behind everything.
   *
   * The background is the frame scaled uniformly until it covers the output, centre-cropped, then
   * blurred. A gap where no clip plays has no frame to blur, and fills with black instead.
   *
   * @property radius The blur's standard deviation as a fraction of the output frame's shorter
   *   side, in `0f..1f`, so the same edit blurs identically at any export resolution.
   * @property dim How far the background is darkened toward black, in `0f..1f`. The background's
   *   encoded color channels are multiplied by `1 - dim`, so `0f` leaves it alone, `0.5f` halves
   *   the stored value and `1f` is black. The multiply lands on the encoded value rather than on
   *   linear light, so a backend whose color pipeline works in linear light compensates for its
   *   own transfer curve. Applies only to the background, never to the clip's own pixels.
   */
  @Immutable
  @Poko
  public class Blurred(
    public val radius: Float = 0.04f,
    public val dim: Float = 0f,
  ) : Fill

  public companion object {
    /**
     * Opaque black, which is what every backend wrote before a fill could be authored.
     */
    public val Black: Fill = Solid(ArgbColor.Black)

    /**
     * Opaque white.
     */
    public val White: Fill = Solid(ArgbColor.White)

    /**
     * A blurred copy of the frame at the default radius, undimmed.
     */
    public val Blur: Fill = Blurred()
  }
}
