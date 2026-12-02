package dev.jordond.filmstrip.test

import dev.jordond.filmstrip.geometry.Size

public object HeicColorPictures {
  public val TWELVE_BIT_YCBCR: List<Int> = AvifColorPictures.TWELVE_BIT_YCBCR

  public val TWELVE_BIT_ITEM: HeifThumbnail
    get() =
      HeifThumbnail("hvc1", HeifStills.box("hvcC", TWELVE_BIT_CONFIGURATION.hex()), TWELVE_BIT_CODESTREAM.hex(), SIZE)

  public fun twelveBit(nclx: CicpTag): ByteArray {
    val item = TWELVE_BIT_ITEM
    return HeifStills.still("heic", item.itemType, item.configuration, item.codestream, SIZE, nclx, bitDepth = 12)
  }

  private val SIZE = Size(64, 64)

  private const val TWELVE_BIT_CONFIGURATION =
    "01040800000099b800000000fff000fcfdfcfc00000f03" +
      "a00001001740010c01ffff04080000030099b80000030000ff959809" +
      "a10001002642010104080000030099b80000030000ffa02081045296566924cae01000003e8000003e8080" +
      "a2000100064401c171a912"
  private const val TWELVE_BIT_CODESTREAM =
    "00000084" +
      "2801af05b8100c001b20188f11757291607d7d7d7d83ababababababac3de2bfffe44ed7ffffe9a43f4cf274c3469570a3e028f80a3e" +
      "028f80a3f7e8fdfa3f7e8fdfa3f7e8fdfa3f7e8f939ffec7ba007ffadfffd6effd6affac5fea97faa5fea97faa5fea9ffaa7fea9ffaa7f" +
      "ea9ffaa7fea9ffaa6e76cda8aaa96c3d57da21e5980260"
}
