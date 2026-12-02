package dev.jordond.filmstrip.color

import dev.jordond.filmstrip.color.icc.IccCurve
import dev.jordond.filmstrip.media.HdrTransfer
import kotlin.math.pow

internal val Cicp.isSupported: Boolean
  get() = primaries in CICP_PRIMARIES && cicpCurve(transfer) != null

internal val Cicp.isUnspecified: Boolean
  get() = primaries == UNSPECIFIED || transfer == UNSPECIFIED

internal val Cicp.hdrTransfer: HdrTransfer?
  get() =
    when (transfer) {
      PQ_TRANSFER -> HdrTransfer.Pq
      HLG_TRANSFER -> HdrTransfer.Hlg
      else -> null
    }

internal fun cicpChromaticities(primaries: Int): DoubleArray? = CICP_PRIMARIES[primaries]

internal fun cicpCurve(transfer: Int): IccCurve? =
  when (transfer) {
    1, 6, 11, 14, 15 -> BT1886_CURVE
    4 -> GAMMA_22_CURVE
    5 -> GAMMA_28_CURVE
    7 -> SMPTE_240M_CURVE
    8 -> IccCurve.Identity
    SRGB_TRANSFER -> SRGB_CURVE
    PQ_TRANSFER -> IccCurve.Pq
    17 -> ST_428_CURVE
    HLG_TRANSFER -> IccCurve.HlgScene
    else -> null
  }

internal val SRGB_CURVE: IccCurve = IccCurve.Srgb

internal const val SRGB_PRIMARIES = 1
internal const val SRGB_TRANSFER = 13

private val BT1886_CURVE = IccCurve.Gamma(2.4)
private val GAMMA_22_CURVE = IccCurve.Gamma(GAMMA_22_EXPONENT)
private val GAMMA_28_CURVE = IccCurve.Gamma(GAMMA_28_EXPONENT)
private val SMPTE_240M_CURVE =
  IccCurve.Parametric(
    3,
    doubleArrayOf(
      1 / POWER_SEGMENT_EXPONENT,
      1 / SMPTE_240M_ALPHA,
      (SMPTE_240M_ALPHA - 1) / SMPTE_240M_ALPHA,
      1 / SMPTE_240M_SLOPE,
      SMPTE_240M_SLOPE * SMPTE_240M_BETA,
    ),
  )
private val ST_428_CURVE =
  IccCurve.Parametric(1, doubleArrayOf(ST_428_EXPONENT, ST_428_PEAK.pow(1 / ST_428_EXPONENT), 0.0))

private const val UNSPECIFIED = 2
private const val PQ_TRANSFER = 16
private const val HLG_TRANSFER = 18

private val D65 = doubleArrayOf(0.3127, 0.3290)
private val ILLUMINANT_C = doubleArrayOf(0.310, 0.316)
private val SMPTE_170M = doubleArrayOf(0.630, 0.340, 0.310, 0.595, 0.155, 0.070) + D65
private val P3 = doubleArrayOf(0.680, 0.320, 0.265, 0.690, 0.150, 0.060)

private val CICP_PRIMARIES: Map<Int, DoubleArray> =
  mapOf(
    SRGB_PRIMARIES to doubleArrayOf(0.640, 0.330, 0.300, 0.600, 0.150, 0.060) + D65,
    4 to doubleArrayOf(0.67, 0.33, 0.21, 0.71, 0.14, 0.08) + ILLUMINANT_C,
    5 to doubleArrayOf(0.64, 0.33, 0.29, 0.60, 0.15, 0.06) + D65,
    6 to SMPTE_170M,
    7 to SMPTE_170M,
    8 to doubleArrayOf(0.681, 0.319, 0.243, 0.692, 0.145, 0.049) + ILLUMINANT_C,
    9 to doubleArrayOf(0.708, 0.292, 0.170, 0.797, 0.131, 0.046) + D65,
    10 to doubleArrayOf(1.0, 0.0, 0.0, 1.0, 0.0, 0.0, 1 / 3.0, 1 / 3.0),
    11 to P3 + doubleArrayOf(0.314, 0.351),
    12 to P3 + D65,
    22 to doubleArrayOf(0.630, 0.340, 0.295, 0.605, 0.155, 0.077) + D65,
  )
