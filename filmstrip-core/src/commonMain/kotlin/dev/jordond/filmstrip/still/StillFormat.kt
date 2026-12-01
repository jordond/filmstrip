@file:OptIn(ExperimentalObjCRefinement::class)

package dev.jordond.filmstrip.still

import dev.jordond.filmstrip.InternalFilmstripApi
import kotlin.experimental.ExperimentalObjCRefinement
import kotlin.native.HiddenFromObjC

/**
 * An image format a still can be encoded in.
 *
 * [Png] and [Jpeg] are writable on every target. [Webp] is not, and says so on its own entry.
 *
 * The set is open and grows in minor versions, so a `when` over it needs an `else`.
 */
@SubclassOptInRequired(InternalFilmstripApi::class)
public interface StillFormat {
  /**
   * Returns this member's arm of [StillFormatArm], the view filmstrip's own modules switch on.
   */
  @InternalFilmstripApi
  @HiddenFromObjC
  public fun arm(): StillFormatArm

  /**
   * PNG. Lossless, so [StillSpec.quality] has no effect on it.
   */
  public data object Png : StillFormat {
    @InternalFilmstripApi
    @HiddenFromObjC
    override fun arm(): StillFormatArm = StillFormatArm.Png
  }

  /**
   * JPEG. Lossy, and [StillSpec.quality] chooses how lossy.
   */
  public data object Jpeg : StillFormat {
    @InternalFilmstripApi
    @HiddenFromObjC
    override fun arm(): StillFormatArm = StillFormatArm.Jpeg
  }

  /**
   * WebP, the one format that is not writable everywhere.
   *
   * Android and a browser encode it. The JDK ships no WebP writer, and Apple's ImageIO reads WebP
   * on systems where it will not write it, so both refuse with
   * [dev.jordond.filmstrip.FilmstripError.UnsupportedStillFormat] naming the target rather
   * than handing back a file that is not WebP. Ask for [Png] or [Jpeg] in code that has to run on
   * all four.
   */
  public data object Webp : StillFormat {
    @InternalFilmstripApi
    @HiddenFromObjC
    override fun arm(): StillFormatArm = StillFormatArm.Webp
  }

  public companion object {
    /**
     * Every member, in declaration order.
     */
    public val entries: List<StillFormat> = listOf(Png, Jpeg, Webp)
  }
}

/**
 * The sealed view of [StillFormat] that filmstrip's own modules switch on, so a `when` over it lists every member.
 *
 * Each arm mirrors the member of [StillFormat] with the same name and is reached through [StillFormat.arm]. It shares
 * no supertype with [StillFormat], so a consumer's list of members still infers [StillFormat].
 */
@InternalFilmstripApi
@HiddenFromObjC
public sealed interface StillFormatArm {
  /**
   * The arm of [StillFormat.Png].
   */
  @InternalFilmstripApi
  public data object Png : StillFormatArm

  /**
   * The arm of [StillFormat.Jpeg].
   */
  @InternalFilmstripApi
  public data object Jpeg : StillFormatArm

  /**
   * The arm of [StillFormat.Webp].
   */
  @InternalFilmstripApi
  public data object Webp : StillFormatArm
}
