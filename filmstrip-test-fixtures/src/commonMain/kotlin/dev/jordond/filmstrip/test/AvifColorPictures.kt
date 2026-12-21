package dev.jordond.filmstrip.test

import dev.jordond.filmstrip.picture.pictureYcbcrCoding

public object AvifColorPictures {
  public val AVIF_CODESTREAM_LIMITED: AvifPicture =
    AvifPicture(
      "AVIF no nclx, codestream limited",
      nclx = null,
      profile = null,
      ColorPictures.FLAT_YCBCR,
      ownCodestream = AvifPicture.LIMITED_CODESTREAM,
    )

  public val AVIF_CODESTREAM_BT709_LIMITED: AvifPicture =
    AvifPicture(
      "AVIF no nclx, codestream BT.709 limited",
      nclx = null,
      profile = null,
      ColorPictures.FLAT_YCBCR,
      ownCodestream = AvifPicture.BT709_LIMITED_CODESTREAM,
    )

  public val AVIF_CODESTREAM_PQ_LIMITED: AvifPicture =
    AvifPicture(
      "AVIF no nclx, codestream PQ limited",
      nclx = null,
      profile = null,
      ColorPictures.FLAT_YCBCR,
      ownCodestream = PQ_LIMITED_CODESTREAM,
    )

  public val NCLX_IDENTITY_444: AvifPicture =
    AvifPicture(
      "nclx identity 4:4:4",
      CicpTag(1, 13, 0, true),
      profile = null,
      ColorPictures.FLAT_YCBCR,
      ownCodestream = AvifPicture.IDENTITY_444_CODESTREAM,
      configuration = AvifPicture.IDENTITY_444_CONFIGURATION,
    )

  public val NCLX_UNSPECIFIED_IDENTITY_444: AvifPicture =
    AvifPicture(
      "nclx unspecified identity 4:4:4",
      CicpTag(2, 2, 0, true),
      profile = null,
      ColorPictures.FLAT_YCBCR,
      ownCodestream = AvifPicture.IDENTITY_444_CODESTREAM,
      configuration = AvifPicture.IDENTITY_444_CONFIGURATION,
    )

  public val NCLX_IDENTITY_AVIFS: List<AvifPicture> = listOf(NCLX_IDENTITY_444, NCLX_UNSPECIFIED_IDENTITY_444)

  public val CODESTREAM_COLOR_AVIFS: List<AvifPicture> =
    listOf(AVIF_CODESTREAM_LIMITED, AVIF_CODESTREAM_BT709_LIMITED, NCLX_IDENTITY_444)

  public val TWELVE_BIT_YCBCR: List<Int> = listOf(2104, 1472, 2932)

  public fun twelveBit(nclx: CicpTag): AvifPicture =
    AvifPicture(
      "nclx $nclx, twelve-bit",
      nclx,
      profile = null,
      TWELVE_BIT_YCBCR,
      fullCodestream = TWELVE_BIT_FULL_CODESTREAM,
      limitedCodestream = TWELVE_BIT_LIMITED_CODESTREAM,
      configuration = TWELVE_BIT_CONFIGURATION,
      bitDepth = TWELVE_BITS,
    )

  private const val TWELVE_BIT_FULL_CODESTREAM = "0a065808bf6f384032131000000007c752bf0470a7e834c0d1d0bbff30"
  private const val TWELVE_BIT_LIMITED_CODESTREAM = "0a065808bf6f184032131000000007c752bf0470a7e834c0d1d0bbff30"
  private const val TWELVE_BIT_CONFIGURATION = "81406c00"
  private const val TWELVE_BITS = 12

  private const val PQ_LIMITED_CODESTREAM = "0a081808bfec84880482320c10000002dd90816283ea9354"
}

public fun landedRgb(
  bytes: ByteArray,
  ycbcr: List<Int>,
): IntArray {
  val coding = checkNotNull(pictureYcbcrCoding(bytes)) { "core reads no YCbCr coding for this picture" }
  return ycbcrToRgb(ycbcr[0], ycbcr[1], ycbcr[2], coding.matrix, coding.primaries, coding.transfer, coding.fullRange)
}
