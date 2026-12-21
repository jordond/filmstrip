package dev.jordond.filmstrip.test

import dev.jordond.filmstrip.geometry.Size

public class PngPicture internal constructor(
  public val name: String,
  public val color: PngColor,
  public val profile: ByteArray?,
  public val texel: Int,
) {
  public fun pngOf(size: Size): ByteArray = OverlayPixels.pngOf(size, texel, profile, color)

  override fun toString(): String = name
}

public class HdrPngPicture internal constructor(
  public val name: String,
  public val cicp: CicpTag,
  public val texel: List<Int>,
) {
  public fun pngOf(size: Size): ByteArray = OverlayPixels.sixteenBitPngOf(size, texel, PngColor(cicp = cicp))

  override fun toString(): String = name
}

public object ColorPictures {
  private val HDR_TEXEL = listOf(0xA000, 0x8000, 0x6000, 0xFFFF)
  internal val FLAT_YCBCR = listOf(128, 96, 176)
  private val EDGE_YCBCR = listOf(26, 250, 120)

  public const val TEXEL: Int = 0xFFA06048.toInt()

  public val CICP_DISPLAY_P3: PngPicture = png("cICP Display P3", PngColor(cicp = CicpTag(12, 13, 0, true)))

  public val CICP_BT709: PngPicture = png("cICP BT.709", PngColor(cicp = CicpTag(1, 1, 0, true)))

  public val CICP_LINEAR: PngPicture = png("cICP linear", PngColor(cicp = CicpTag(1, 8, 0, true)))

  public val GAMMA_LINEAR: PngPicture = png("gAMA linear", PngColor(gamma = LINEAR_GAMMA))

  public val GAMMA_SRGB: PngPicture =
    png("gAMA sRGB", PngColor(gamma = SRGB_GAMMA, chromaticities = Chromaticities.REC_709))

  public val GAMMA_DISPLAY_P3: PngPicture =
    png("gAMA Display P3", PngColor(gamma = SRGB_GAMMA, chromaticities = Chromaticities.DISPLAY_P3))

  public val CHROMATICITIES_DISPLAY_P3: PngPicture =
    png("cHRM Display P3", PngColor(chromaticities = Chromaticities.DISPLAY_P3))

  public val SRGB_CHUNK: PngPicture = png("sRGB chunk", PngColor(srgbIntent = 0))

  public val PRECEDENCE: PngPicture =
    PngPicture(
      name = "cICP over iCCP over gAMA",
      color = PngColor(cicp = CicpTag(12, 13, 0, true), gamma = LINEAR_GAMMA),
      profile = IccPictures.SRGB.profile,
      texel = TEXEL,
    )

  public val ICCP_OVER_GAMMA: PngPicture =
    PngPicture(
      name = "iCCP over gAMA",
      color = PngColor(gamma = LINEAR_GAMMA),
      profile = IccPictures.DISPLAY_P3.profile,
      texel = TEXEL,
    )

  public val SRGB_OVER_GAMMA: PngPicture =
    png("sRGB over gAMA", PngColor(gamma = LINEAR_GAMMA, srgbIntent = 0))

  public val PNGS: List<PngPicture> =
    listOf(
      CICP_DISPLAY_P3,
      CICP_BT709,
      CICP_LINEAR,
      GAMMA_LINEAR,
      GAMMA_SRGB,
      GAMMA_DISPLAY_P3,
      CHROMATICITIES_DISPLAY_P3,
      SRGB_CHUNK,
      PRECEDENCE,
      ICCP_OVER_GAMMA,
      SRGB_OVER_GAMMA,
    )

  public val CICP_PQ: HdrPngPicture = HdrPngPicture("cICP PQ", CicpTag(9, 16, 0, true), HDR_TEXEL)

  public val CICP_HLG: HdrPngPicture = HdrPngPicture("cICP HLG", CicpTag(9, 18, 0, true), HDR_TEXEL)

  public val HDR_PNGS: List<HdrPngPicture> = listOf(CICP_PQ, CICP_HLG)

  public val NCLX_DISPLAY_P3: AvifPicture = avif("nclx Display P3", CicpTag(12, 13, 6, true))

  public val NCLX_DISPLAY_P3_WITH_PROFILE: AvifPicture =
    avif("nclx Display P3 with prof", CicpTag(12, 13, 6, true), IccPictures.LINEAR_SRGB.profile)

  public val NCLX_BT709_LIMITED: AvifPicture = avif("nclx BT.709 limited", CicpTag(1, 13, 1, false))

  public val NCLX_UNSPECIFIED: AvifPicture = avif("nclx unspecified", CicpTag(2, 2, 6, true))

  public val PROFILE_DISPLAY_P3: AvifPicture =
    AvifPicture("prof Display P3", nclx = null, IccPictures.DISPLAY_P3.profile, FLAT_YCBCR)

  public val AVIFS: List<AvifPicture> =
    listOf(NCLX_DISPLAY_P3, NCLX_DISPLAY_P3_WITH_PROFILE, NCLX_BT709_LIMITED, NCLX_UNSPECIFIED, PROFILE_DISPLAY_P3)

  public val HEIC_NCLX_BT709_FULL: HeicPicture = heic("HEIC nclx BT.709 full", CicpTag(1, 13, 1, true))

  public val HEIC_NCLX_BT601_FULL: HeicPicture = heic("HEIC nclx BT.601 full", CicpTag(1, 13, 6, true))

  public val HEIC_NCLX_BT709_LIMITED: HeicPicture = heic("HEIC nclx BT.709 limited", CicpTag(1, 13, 1, false))

  public val HEIC_PROFILE_DISPLAY_P3: HeicPicture =
    HeicPicture("HEIC prof Display P3", nclx = null, IccPictures.DISPLAY_P3.profile, FLAT_YCBCR)

  public val HEICS: List<HeicPicture> =
    listOf(HEIC_NCLX_BT709_FULL, HEIC_NCLX_BT601_FULL, HEIC_NCLX_BT709_LIMITED, HEIC_PROFILE_DISPLAY_P3)

  public val HEIC_NCLX_LIMITED_VUI_FULL: HeicPicture =
    heic("HEIC nclx BT.709 limited, VUI full range", CicpTag(1, 13, 1, false), HevcVui.FullRange)

  public val HEIC_NCLX_BT601_VUI_BT709: HeicPicture =
    heic("HEIC nclx BT.601 full, VUI BT.709", CicpTag(1, 13, 6, true), HevcVui.FullRangeBt709)

  public val HEIC_UNTAGGED: HeicPicture = HeicPicture("HEIC untagged", nclx = null, profile = null, FLAT_YCBCR)

  public val HEIC_NCLX_BT709_VUI_DISPLAY_P3: HeicPicture =
    heic("HEIC nclx BT.709 full, VUI Display P3", CicpTag(1, 13, 1, true), HevcVui.FullRangeDisplayP3)

  public val HEIC_SIGNAL_VARIANTS: List<HeicPicture> =
    listOf(HEIC_NCLX_LIMITED_VUI_FULL, HEIC_NCLX_BT601_VUI_BT709, HEIC_UNTAGGED, HEIC_NCLX_BT709_VUI_DISPLAY_P3)

  public val HEICS_WITH_SIGNAL_VARIANTS: List<HeicPicture> = HEICS + HEIC_SIGNAL_VARIANTS

  public val NCLX_BT709_FULL_EDGE_CHROMA: AvifPicture =
    AvifPicture(
      "nclx BT.709 full, edge chroma",
      CicpTag(1, 13, 1, true),
      profile = null,
      EDGE_YCBCR,
      EDGE_FULL_CODESTREAM,
      EDGE_LIMITED_CODESTREAM,
    )

  public val HEIC_NCLX_BT709_FULL_EDGE_CHROMA: HeicPicture =
    HeicPicture(
      "HEIC nclx BT.709 full, edge chroma",
      CicpTag(1, 13, 1, true),
      profile = null,
      EDGE_YCBCR,
      slice = EDGE_SLICE,
    )

  public val HEIC_CODESTREAM_BT709_LIMITED: HeicPicture =
    HeicPicture("HEIC no nclx, VUI BT.709 limited", nclx = null, profile = null, FLAT_YCBCR, HevcVui.LimitedRangeBt709)

  public val CODESTREAM_COLOR_HEICS: List<HeicPicture> = listOf(HEIC_CODESTREAM_BT709_LIMITED)

  public val HEIC_NCLX_DISPLAY_P3_PRIMARIES_BT709_MATRIX: HeicPicture =
    heic("HEIC nclx Display P3 primaries, BT.709 matrix", CicpTag(12, 13, 1, true))

  public val EXPORT_REPRESENTATIVES: List<HeifPicture> =
    listOf(HEIC_NCLX_BT709_FULL, NCLX_DISPLAY_P3, HEIC_PROFILE_DISPLAY_P3)

  public val RASTER_REPRESENTATIVES: List<HeifPicture> =
    EXPORT_REPRESENTATIVES + HEIC_NCLX_LIMITED_VUI_FULL + HEIC_NCLX_DISPLAY_P3_PRIMARIES_BT709_MATRIX

  private fun png(
    name: String,
    color: PngColor,
  ): PngPicture = PngPicture(name, color, profile = null, texel = TEXEL)

  private fun avif(
    name: String,
    nclx: CicpTag,
    profile: ByteArray? = null,
  ): AvifPicture = AvifPicture(name, nclx, profile, FLAT_YCBCR)

  private fun heic(
    name: String,
    nclx: CicpTag,
    vui: HevcVui = HevcVui.Unsignalled,
  ): HeicPicture = HeicPicture(name, nclx, profile = null, FLAT_YCBCR, vui)

  private const val EDGE_FULL_CODESTREAM = "0a051808bf6c4232111000000007c824994110cc07ba9dadd5c0"
  private const val EDGE_LIMITED_CODESTREAM = "0a051808bf6c0232111000000007c824994110cc07ba9dadd5c0"
  private const val EDGE_SLICE = "0000001a" + "2801af06786166d57fc43bffdeff9354ffffb45380ef734f6fc0"

  private const val SRGB_GAMMA = 45455
  private const val LINEAR_GAMMA = 100000
}
