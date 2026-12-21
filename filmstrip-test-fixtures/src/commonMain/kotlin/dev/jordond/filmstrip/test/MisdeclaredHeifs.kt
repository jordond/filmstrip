package dev.jordond.filmstrip.test

import dev.jordond.filmstrip.geometry.Size

public object MisdeclaredHeifs {
  private val avif = ColorPictures.NCLX_BT709_LIMITED.thumbnail()
  private val heic = ColorPictures.HEIC_NCLX_BT709_LIMITED.thumbnail()

  public fun avif(declared: Size): ByteArray = still("avif", avif, declared)

  public fun heic(declared: Size): ByteArray = still("heic", heic, declared)

  public fun avifGrid(declared: Size): ByteArray =
    HeifStills.grid("avif", avif.itemType, avif.configuration, avif.codestream, declared)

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
