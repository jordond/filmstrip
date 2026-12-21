package dev.jordond.filmstrip.test

public class Chromaticities(
  public val whiteX: Int,
  public val whiteY: Int,
  public val redX: Int,
  public val redY: Int,
  public val greenX: Int,
  public val greenY: Int,
  public val blueX: Int,
  public val blueY: Int,
) {
  public val values: List<Int> get() = listOf(whiteX, whiteY, redX, redY, greenX, greenY, blueX, blueY)

  public companion object {
    public val REC_709: Chromaticities = Chromaticities(31270, 32900, 64000, 33000, 30000, 60000, 15000, 6000)

    public val DISPLAY_P3: Chromaticities = Chromaticities(31270, 32900, 68000, 32000, 26500, 69000, 15000, 6000)
  }
}

public class PngColor(
  public val cicp: CicpTag? = null,
  public val gamma: Int? = null,
  public val chromaticities: Chromaticities? = null,
  public val srgbIntent: Int? = null,
)
