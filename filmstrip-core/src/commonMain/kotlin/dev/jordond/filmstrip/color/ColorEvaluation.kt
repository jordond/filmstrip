package dev.jordond.filmstrip.color

import dev.jordond.filmstrip.color.icc.IccCurve
import dev.jordond.filmstrip.color.icc.IccProfile
import dev.jordond.filmstrip.color.icc.MatrixTrcProfile
import dev.jordond.filmstrip.color.icc.PCS_WHITE
import dev.jordond.filmstrip.media.HdrTransfer

internal fun PictureColor.evaluator(): ColorEvaluation? =
  when (this) {
    is Icc -> {
      parsed?.let { ColorEvaluation(it, transfer = null) }
    }
    is Cicp -> {
      if (isSrgb || !isSupported) {
        null
      } else {
        describedProfile(cicpChromaticities(primaries), cicpCurve(transfer))?.let { ColorEvaluation(it, hdrTransfer) }
      }
    }
    is PngGamma -> {
      if (isSrgb || gamma?.let { it <= 0 } == true) {
        null
      } else {
        describedProfile(chromaticities?.values ?: SRGB_CHROMATICITIES, gamma?.let { pngCurve(it) } ?: SRGB_CURVE)
          ?.let { ColorEvaluation(it, transfer = null) }
      }
    }
  }

internal class ColorEvaluation(
  val profile: IccProfile,
  val transfer: HdrTransfer?,
)

internal fun describedProfile(
  chromaticities: DoubleArray?,
  curve: IccCurve?,
): IccProfile? {
  if (chromaticities == null || curve == null) return null
  val toXyz = rgbToXyz(chromaticities) ?: return null
  val white = xyToXyz(chromaticities[6], chromaticities[7])
  val d50 = multiply(bradford(white, PCS_WHITE), toXyz)
  if (d50.any { !it.isFinite() }) return null
  return MatrixTrcProfile(DoubleArray(9) { d50[(it % 3) * 3 + it / 3] }, List(3) { curve })
}

private fun pngCurve(gamma: Int): IccCurve = IccCurve.Gamma(PNG_UNIT / gamma)

private val SRGB_CHROMATICITIES = REC709_CHROMATICITIES.values
