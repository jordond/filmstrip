@file:OptIn(ExperimentalObjCRefinement::class)

package dev.jordond.filmstrip.edit

import dev.drewhamilton.poko.Poko
import dev.jordond.filmstrip.ExperimentalFilmstripApi
import dev.jordond.filmstrip.InternalFilmstripApi
import dev.jordond.filmstrip.geometry.AspectRatio
import dev.jordond.filmstrip.geometry.Size
import kotlin.experimental.ExperimentalObjCRefinement
import kotlin.native.HiddenFromObjC

/**
 * The frame a composition's clips land in, before the composition's own geometry effects and the export's height.
 *
 * Each clip lands in this frame by its own fit, and the composition's [Composition.fill] covers what it leaves.
 * Composition geometry effects then run on the frame, and `ExportSpec.heightPx` applies last.
 *
 * The set is open and grows in minor versions, so a `when` over it needs an `else`.
 */
@SubclassOptInRequired(InternalFilmstripApi::class)
public interface OutputFrame {
  /**
   * Returns this member's arm of [OutputFrameArm], the view filmstrip's own modules switch on.
   */
  @InternalFilmstripApi
  @HiddenFromObjC
  public fun arm(): OutputFrameArm

  /**
   * The frame of the primary track's first clip that carries video, after that clip's and its track's effects. A
   * leading still is passed over for the first clip that decodes video, and a track of stills alone takes the first
   * still's frame.
   */
  public data object Auto : OutputFrame {
    @InternalFilmstripApi
    @HiddenFromObjC
    override fun arm(): OutputFrameArm = OutputFrameArm.Auto
  }

  /**
   * The [Auto] frame's height at [aspect], the same frame a composition `crop(aspect, Fit.Contain)` placed before every
   * other composition effect leaves.
   *
   * @property aspect The width over height of the frame. Both sides are positive.
   * @throws IllegalArgumentException when a side of [aspect] is zero or less.
   */
  @Poko
  @ExperimentalFilmstripApi
  public class Aspect(
    public val aspect: AspectRatio,
  ) : OutputFrame {
    @InternalFilmstripApi
    @HiddenFromObjC
    override fun arm(): OutputFrameArm = OutputFrameArm.Aspect(this)

    init {
      require(aspect.width > 0 && aspect.height > 0) {
        "An output frame's aspect has two positive sides, got ${aspect.width}:${aspect.height}."
      }
    }
  }

  /**
   * Exactly [size], whatever the clips measure, the same frame `crop(aspect, Fit.Contain)` then `scale(height)` leaves
   * as the first composition effects. A `heightPx` on the export is taken as given against it, above or below
   * [size]'s height, the way a composition framed by a still reads it.
   *
   * @property size The frame in pixels. Both sides are positive.
   * @throws IllegalArgumentException when a side of [size] is zero or less.
   */
  @Poko
  @ExperimentalFilmstripApi
  public class Fixed(
    public val size: Size,
  ) : OutputFrame {
    @InternalFilmstripApi
    @HiddenFromObjC
    override fun arm(): OutputFrameArm = OutputFrameArm.Fixed(this)

    init {
      require(size.width > 0 && size.height > 0) {
        "An output frame has two positive sides, got ${size.width}x${size.height} px."
      }
    }
  }
}

/**
 * The sealed view of [OutputFrame] that filmstrip's own modules switch on, so a `when` over it lists every member.
 *
 * Each arm mirrors the member of [OutputFrame] with the same name and is reached through [OutputFrame.arm]. It shares
 * no supertype with [OutputFrame], so a consumer's list of members still infers [OutputFrame].
 */
@InternalFilmstripApi
@HiddenFromObjC
public sealed interface OutputFrameArm {
  /**
   * The arm of [OutputFrame.Auto].
   */
  @InternalFilmstripApi
  public data object Auto : OutputFrameArm

  /**
   * The arm of [OutputFrame.Aspect].
   */
  @InternalFilmstripApi
  public class Aspect(
    public val source: OutputFrame.Aspect,
  ) : OutputFrameArm

  /**
   * The arm of [OutputFrame.Fixed].
   */
  @InternalFilmstripApi
  public class Fixed(
    public val source: OutputFrame.Fixed,
  ) : OutputFrameArm
}
