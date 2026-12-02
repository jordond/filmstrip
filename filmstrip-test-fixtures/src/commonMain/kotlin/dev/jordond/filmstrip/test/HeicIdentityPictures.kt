package dev.jordond.filmstrip.test

import dev.jordond.filmstrip.geometry.Size

public object HeicIdentityPictures {
  public val YCBCR: List<Int> = listOf(120, 60, 155)

  public val ITEM: HeifThumbnail
    get() = HeifThumbnail("hvc1", HeifStills.box("hvcC", CONFIGURATION.hex()), CODESTREAM.hex(), SIZE)

  public val TEN_BIT_YCBCR: List<Int> = listOf(600, 300, 900)

  public val TEN_BIT_ITEM: HeifThumbnail
    get() = HeifThumbnail("hvc1", HeifStills.box("hvcC", TEN_BIT_CONFIGURATION.hex()), TEN_BIT_CODESTREAM.hex(), SIZE)

  public val TWELVE_BIT_ITEM: HeifThumbnail
    get() =
      HeifThumbnail("hvc1", HeifStills.box("hvcC", TWELVE_BIT_CONFIGURATION.hex()), TWELVE_BIT_CODESTREAM.hex(), SIZE)

  public fun bytes(nclx: CicpTag): ByteArray =
    HeifStills.still("heic", ITEM.itemType, ITEM.configuration, ITEM.codestream, SIZE, nclx = nclx)

  public fun tenBitBytes(nclx: CicpTag): ByteArray {
    val item = TEN_BIT_ITEM
    return HeifStills.still("heic", item.itemType, item.configuration, item.codestream, SIZE, nclx, bitDepth = 10)
  }

  public fun twelveBitBytes(nclx: CicpTag): ByteArray {
    val item = TWELVE_BIT_ITEM
    return HeifStills.still("heic", item.itemType, item.configuration, item.codestream, SIZE, nclx, bitDepth = 12)
  }

  private val SIZE = Size(64, 64)

  private const val CONFIGURATION =
    "0104080000009e3800000000fff000fcfff8f800000f03" +
      "a00001001740010c01ffff0408000003009e380000030000ff959809" +
      "a1000100254201010408000003009e380000030000ff90041020b2cacd24995c02000007d0000007d010" +
      "a2000100084401c17030629120"
  private const val CODESTREAM =
    "00000054" +
      "2801af05b8100c00f0259fff7955555577777776543fffe44ed7ffff41f9e012174755d5755d576d9b66d9b66d9b66d96f9ffec7ba00" +
      "7f37e5f878d34d34d555555555555e04cbbb6d4d556b62aac6d28f8cd81f"

  private const val TEN_BIT_CONFIGURATION =
    "0104080000009c3800000000fff000fcfffafa00000f03" +
      "a00001001740010c01ffff0408000003009c380000030000ffba0240" +
      "a1000100254201010408000003009c380000030000ff900410209b2dd49265700800001f4000001f4040" +
      "a2000100084401c17030609120"
  private const val TEN_BIT_CODESTREAM =
    "0000007e" +
      "2801af05b8100c00f015a00ff93ff25fc77e1bd6f5bd6f5bd7f5fd7f5fd7f5fd7f5ca87fffc89dafffff7d5fbe50bcd473b79f5e7d79" +
      "f5e7d7a256895a256895a256895a2567ff3ffd8f7400ffe7fffcfdff3d7f9cbf98bf98bf98bf98bf98ff98ff98ff98ff98ff98ff98ff" +
      "98ef0265ddb6a6aab5b155636947c66c0f80"

  private const val TWELVE_BIT_CONFIGURATION =
    "010408000000983800000000fff000fcfffcfc00000f03" +
      "a00001001740010c01ffff04080000030098380000030000ffba0240" +
      "a10001002642010104080000030098380000030000ff900410208a52dd49265700800001f400000301f404" +
      "a2000100084401c17030609120"
  private const val TWELVE_BIT_CODESTREAM =
    "00000099" +
      "2801af05b8100c00f015a00ffe5bffcb5ff2b7f93bf8fbf8fbf8fbf8fbf8fff8fff8fff8fff8fff8fff8fff8fca87fffc89dafffffdf" +
      "e67efed4efd58df4c17a385e8e17a385e8e17a67de99f7a67de99f7a67de99f7a67de9073ffd8f7400fffa0bfff415ffd037fe7fbfe7" +
      "bbfe7bbfe7bbfe7bbfe7bffe7bffe7bffe7bffe7bffe7bffe7bffe7bef0265ddb6a6aab5b155636947c66c0f80"
}
