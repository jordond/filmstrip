package dev.jordond.filmstrip.still

import dev.jordond.filmstrip.InternalFilmstripApi

/**
 * An image format a still can be encoded in.
 *
 * [Png] and [Jpeg] are writable on every target. [Webp] is not, and says so on its own entry.
 *
 * The set is open and grows in minor versions, so a `when` over it needs an `else`.
 */
public sealed interface StillFormat {
  /**
   * PNG. Lossless, so [StillSpec.quality] has no effect on it.
   */
  public data object Png : StillFormat

  /**
   * JPEG. Lossy, and [StillSpec.quality] chooses how lossy.
   */
  public data object Jpeg : StillFormat

  /**
   * WebP, the one format that is not writable everywhere.
   *
   * Android and a browser encode it. The JDK ships no WebP writer, and Apple's ImageIO reads WebP
   * on systems where it will not write it, so both refuse with
   * [dev.jordond.filmstrip.FilmstripError.UnsupportedStillFormat] naming the target rather
   * than handing back a file that is not WebP. Ask for [Png] or [Jpeg] in code that has to run on
   * all four.
   */
  public data object Webp : StillFormat

  /**
   * The hidden arm. It is never built, and a consumer cannot name it, so their `when` over a [StillFormat]
   * needs an `else`.
   */
  @InternalFilmstripApi
  public data object Unlisted : StillFormat

  public companion object {
    /**
     * Every member, in declaration order.
     */
    public val entries: List<StillFormat> = listOf(Png, Jpeg, Webp)
  }
}
