package dev.jordond.filmstrip.media3.internal.preview

import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.media.HdrTransfer
import dev.jordond.filmstrip.media3.internal.route.LaneCapture
import dev.jordond.filmstrip.media3.internal.route.LaneDrawMode
import dev.jordond.filmstrip.media3.internal.route.LaneMix
import dev.jordond.filmstrip.media3.internal.route.LanePicture
import dev.jordond.filmstrip.media3.internal.route.LayerDraw
import dev.jordond.filmstrip.media3.internal.route.LayerMix
import dev.jordond.filmstrip.media3.internal.route.SECOND_LANE
import kotlin.time.Duration

internal class LayerReadback(
  val pictures: List<Media3Readback>,
  val mix: LayerMix,
)

internal fun layerReadbackOf(
  layer: LayerDraw,
  transfer: HdrTransfer?,
  position: Duration,
  rate: FrameRate,
  spanOn: (Int?) -> Media3Span?,
): LayerReadback? {
  val lanes = layer.lanes
  val first = spanOn(layer.sequence)
  val second = layer.secondSequence?.let(spanOn)
  val picture = LanePicture()
  if (lanes != null && lanes.mode != LaneDrawMode.Show && first != null && second != null) {
    val partnerPicture = LanePicture()
    val partner =
      Media3Readback(
        second,
        second.readbackChain(listOf(LaneCapture(partnerPicture)), second.restampOf(position, rate)),
        emptyList(),
      )
    val upper =
      Media3Readback(
        first,
        first.readbackChain(
          listOf(LaneMix(partnerPicture) { _, _ -> lanes }, LaneCapture(picture)),
          first.restampOf(position, rate),
        ),
        emptyList(),
      )
    return LayerReadback(listOf(partner, upper), LayerMix(picture, layer, transfer))
  }
  val span = (if (lanes?.shownLane == SECOND_LANE) second ?: first else first ?: second) ?: return null
  val shown =
    Media3Readback(
      span,
      span.readbackChain(listOf(LaneCapture(picture)), span.restampOf(position, rate)),
      emptyList(),
    )
  return LayerReadback(listOf(shown), LayerMix(picture, layer, transfer))
}
