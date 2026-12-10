package dev.jordond.filmstrip.transform.internal.negotiation

import dev.jordond.filmstrip.InternalFilmstripApi
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.media.HdrTransfer
import dev.jordond.filmstrip.media.MediaInfo
import dev.jordond.filmstrip.media.MediaSource

/**
 * What a layer asks of a backend, the question an export driver answers with a reason or null.
 *
 * @property hdrTransfer The HDR grade the plan keeps and the layer is mixed on, or null on an SDR plan.
 */
@InternalFilmstripApi
public data class LayerAsk(
  val hdrTransfer: HdrTransfer?,
) {
  /**
   * Whether the plan keeps an HDR grade.
   *
   * This holds for an HLG and a PQ grade alike.
   */
  val hdr: Boolean get() = hdrTransfer != null
}

/**
 * Why a backend cannot draw a layer it has not opted into.
 */
@InternalFilmstripApi
public const val LAYER_UNSUPPORTED: String =
  "This backend cannot draw a track over the primary one yet. Set the track's content to Audio, or export with a " +
    "backend that draws layers."

internal class PlacedLayerAsk(
  val ask: LayerAsk,
  val trackIndex: Int,
)

internal fun layerAsksOf(
  edit: Composition,
  infos: Map<MediaSource, MediaInfo>,
  keepsVideo: Boolean,
  hdrTransfer: HdrTransfer?,
): List<PlacedLayerAsk> {
  if (!keepsVideo) return emptyList()
  val placed = linkedMapOf<LayerAsk, PlacedLayerAsk>()
  edit.tracks.forEachIndexed { index, track ->
    if (!track.isLayerIn(edit, infos)) return@forEachIndexed
    val ask = LayerAsk(hdrTransfer = hdrTransfer)
    placed.getOrPut(ask) { PlacedLayerAsk(ask, index) }
  }
  return placed.values.toList()
}
