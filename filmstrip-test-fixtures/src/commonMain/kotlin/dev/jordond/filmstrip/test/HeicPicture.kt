package dev.jordond.filmstrip.test

import dev.jordond.filmstrip.geometry.Size

public class HeicPicture internal constructor(
  override val name: String,
  override val nclx: CicpTag?,
  override val profile: ByteArray?,
  override val ycbcr: List<Int>,
  public val vui: HevcVui = HevcVui.Unsignalled,
  internal val slice: String = CODESTREAM,
) : HeifPicture {
  override fun codestream(): ByteArray = slice.hex()

  internal fun configuration(): ByteArray = vui.configuration.hex()

  override fun bytes(thumbnail: HeifThumbnail?): ByteArray =
    HeifStills.still(
      brand = "heic",
      itemType = "hvc1",
      configuration = HeifStills.box("hvcC", configuration()),
      codestream = codestream(),
      size = HEIC_SIZE,
      nclx = nclx,
      profile = profile,
      thumbnail = thumbnail,
    )

  override fun gridBytes(thumbnail: HeifThumbnail?): ByteArray =
    HeifStills.grid(
      brand = "heic",
      itemType = "hvc1",
      configuration = HeifStills.box("hvcC", configuration()),
      tile = codestream(),
      tileSize = HEIC_SIZE,
      nclx = nclx,
      thumbnail = thumbnail,
    )

  override fun thumbnail(): HeifThumbnail =
    HeifThumbnail("hvc1", HeifStills.box("hvcC", configuration()), codestream(), HEIC_SIZE)

  override fun toString(): String = name

  internal companion object {
    val HEIC_SIZE = Size(64, 64)

    const val CODESTREAM = "00000015" + "2801af067861867ffff023ff21f9476f01d8453dbf"
  }
}
