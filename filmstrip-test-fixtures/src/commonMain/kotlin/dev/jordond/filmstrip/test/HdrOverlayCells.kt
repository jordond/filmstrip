package dev.jordond.filmstrip.test

import dev.jordond.filmstrip.color.ArgbColor
import dev.jordond.filmstrip.color.authoredHdrNits
import dev.jordond.filmstrip.color.hlgSceneFromNits
import dev.jordond.filmstrip.color.hlgSignalFromScene
import dev.jordond.filmstrip.color.nitsFromSignal
import dev.jordond.filmstrip.color.signalFromNits
import dev.jordond.filmstrip.color.tenBitCodesFromSignal
import dev.jordond.filmstrip.media.HdrTransfer
import kotlin.math.abs

public object HdrOverlayCells {
  public val WHITE: ArgbColor = ArgbColor.White

  public val BLACK: ArgbColor = ArgbColor.Black

  public data class Cell(
    val overlay: ArgbColor,
    val background: ArgbColor,
    val opacity: Float,
  ) {
    public val isBlend: Boolean
      get() = opacity < 1f && (overlay.argb and RGB) != (background.argb and RGB)

    public fun nits(): FloatArray = OverlayPixels.hdrSourceOver(authoredHdrNits(background), overlay, opacity)

    public fun codes(transfer: HdrTransfer): IntArray = tenBitCodesFromSignal(transfer.signalFromNits(nits()))

    public fun signalBlendNits(transfer: HdrTransfer): FloatArray = transfer.nitsFromSignal(signalBlend(transfer))

    public fun signalBlendCodes(transfer: HdrTransfer): IntArray = tenBitCodesFromSignal(signalBlend(transfer))

    public fun srgbBlendNits(): FloatArray {
      val (red, green, blue) =
        AuthoredColors.channelsOf(background).zip(AuthoredColors.channelsOf(overlay)) { under, over ->
          OverlayPixels.sourceOver(under, over, opacity) / AuthoredColors.FULL_SCALE
        }
      return authoredHdrNits(red, green, blue)
    }

    public fun srgbBlendCodes(transfer: HdrTransfer): IntArray =
      tenBitCodesFromSignal(transfer.signalFromNits(srgbBlendNits()))

    public fun wrongBlendMiss(transfer: HdrTransfer): Int {
      val rule = codes(transfer)
      return minOf(codeMiss(rule, signalBlendCodes(transfer)), codeMiss(rule, srgbBlendCodes(transfer)))
    }

    public fun hlgSceneLightSignal(): FloatArray {
      val over = hlgSceneFromNits(authoredHdrNits(overlay))
      val under = hlgSceneFromNits(authoredHdrNits(background))
      return FloatArray(3) { hlgSignalFromScene(opacity * over[it] + (1f - opacity) * under[it]) }
    }

    private fun signalBlend(transfer: HdrTransfer): FloatArray {
      val over = transfer.signalFromNits(authoredHdrNits(overlay))
      val under = transfer.signalFromNits(authoredHdrNits(background))
      return FloatArray(3) { opacity * over[it] + (1f - opacity) * under[it] }
    }
  }

  public val CELLS: List<Cell> =
    listOf(1f, HALF, QUARTER).flatMap { opacity ->
      listOf(WHITE, AuthoredColors.MID_GREY, AuthoredColors.MID_GREEN).map { overlay ->
        Cell(overlay, AuthoredColors.MID_GREY, opacity)
      }
    } +
      listOf(HALF, QUARTER).flatMap { opacity ->
        listOf(WHITE, AuthoredColors.MID_GREY).map { overlay -> Cell(overlay, BLACK, opacity) }
      }

  public val BLENDS: List<Cell> = CELLS.filter { it.isBlend }

  public val SMALLEST_WRONG_BLEND_MISS: Int =
    HdrTransfer.entries.minOf { transfer -> BLENDS.minOf { it.wrongBlendMiss(transfer) } }

  public val MAX_BLEND_TOLERANCE: Int = (SMALLEST_WRONG_BLEND_MISS - 1).floorDiv(2)

  private fun codeMiss(
    codes: IntArray,
    other: IntArray,
  ): Int = codes.indices.maxOf { abs(codes[it] - other[it]) }

  private const val RGB = 0xFFFFFF
  private const val HALF = 0.5f
  private const val QUARTER = 0.25f
}
