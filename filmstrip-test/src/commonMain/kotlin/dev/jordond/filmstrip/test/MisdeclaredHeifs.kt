package dev.jordond.filmstrip.test

import dev.jordond.filmstrip.InternalFilmstripApi
import dev.jordond.filmstrip.geometry.Size

/**
 * AVIF and HEIC stills with a coded item that declares another size than its codestream holds, each written by
 * [HeifStills] around a stock codestream that decodes on its own.
 *
 * The AVIF codestreams hold 8 by 8 and the HEIC one 64 by 64.
 */
@InternalFilmstripApi
public object MisdeclaredHeifs {
  private val avif = ColorPictures.NCLX_BT709_LIMITED.thumbnail()
  private val heic = ColorPictures.HEIC_NCLX_BT709_LIMITED.thumbnail()

  /**
   * An AVIF whose one coded item declares [declared].
   *
   * @param declared The size the item's `ispe` gives.
   */
  public fun avif(declared: Size): ByteArray = still("avif", avif, declared)

  /**
   * A HEIC whose one coded item declares [declared].
   *
   * @param declared The size the item's `ispe` gives.
   */
  public fun heic(declared: Size): ByteArray = still("heic", heic, declared)

  /**
   * An AVIF whose primary item is a two by two `grid` of tiles that each declare [declared].
   *
   * @param declared The size every tile's `ispe` gives, which the grid's own size is four of.
   */
  public fun avifGrid(declared: Size): ByteArray =
    HeifStills.grid("avif", avif.itemType, avif.configuration, avif.codestream, declared)

  /**
   * An AVIF whose primary item declares the size it holds and whose alpha item declares [declared].
   *
   * @param declared The size the alpha item's `ispe` gives.
   */
  public fun avifAlpha(declared: Size): ByteArray {
    val plane = AlphaPlanes.avif()
    val alpha = HeifAlphaPlane(plane.itemType, plane.configuration, plane.codestream, declared)
    return still("avif", avif, avif.size, alpha)
  }

  private fun still(
    brand: String,
    item: HeifThumbnail,
    declared: Size,
    alpha: HeifAlphaPlane? = null,
  ): ByteArray = HeifStills.still(brand, item.itemType, item.configuration, item.codestream, declared, alpha = alpha)
}
