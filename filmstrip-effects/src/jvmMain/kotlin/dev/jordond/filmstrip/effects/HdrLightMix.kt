package dev.jordond.filmstrip.effects

import dev.jordond.filmstrip.InternalFilmstripApi
import dev.jordond.filmstrip.effect.FilterNode
import dev.jordond.filmstrip.effect.Sidecar
import dev.jordond.filmstrip.media.HdrTransfer

/**
 * The branches that mix two opaque frames on a kept HDR grade in linear display light.
 *
 * [toLight] carries a frame from the grade's ten-bit Y'CbCr onto planar float display light, the same reading
 * [hdrLightOver] gives its frames. A `blend` over two such branches with a weight per frame mixes them in light.
 * [encode] turns that light back into the grade's signal and [toGrade] writes the signal as the grade's ten-bit 4:4:4
 * Y'CbCr, tagged with no color attributes, so the caller sets the grade on it again. [encode] is the costly step, a
 * `geq` that takes `enable`, so a caller can run it only on the frames it mixes.
 *
 * Every table the branches read is in [sidecars].
 *
 * @property toLight The nodes for each frame of the mix.
 * @property encode The node after the blend that encodes light as the grade's signal.
 * @property toGrade The nodes after [encode].
 * @property sidecars Every table the nodes read.
 */
@InternalFilmstripApi
public class HdrLightMix internal constructor(
  public val toLight: List<FilterNode>,
  public val encode: FilterNode,
  public val toGrade: List<FilterNode>,
  public val sidecars: List<Sidecar>,
)

/**
 * The [HdrLightMix] branches for a grade on [transfer].
 *
 * A frame is brought to the grade's ten-bit 4:4:4 Y'CbCr first, so a frame of any depth or chroma grid is read through
 * the same tables.
 */
@InternalFilmstripApi
public fun hdrLightMix(transfer: HdrTransfer): HdrLightMix {
  val tables = mutableListOf<Sidecar>()
  val toLight =
    listOf(GRADE_FORMAT) + GRADE_TO_FLOAT + tables.signalFromGrade() + tables.displayLightFromSignal(transfer)
  return HdrLightMix(
    toLight = toLight,
    encode = geq(signalFromDisplayLight(transfer, PIXEL).mapIndexed { channel, signal -> shifted(signal, channel) }),
    toGrade = tables.shiftedSignalToGrade(),
    sidecars = tables.distinct(),
  )
}

private val GRADE_FORMAT = FilterNode("format", "pix_fmts" to "yuv444p10le")
