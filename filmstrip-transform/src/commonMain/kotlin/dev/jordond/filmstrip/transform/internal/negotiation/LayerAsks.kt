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
 * @property transitions Whether a clip on the layer has a transition into or out of it.
 * @property looping Whether the layer loops.
 */
@InternalFilmstripApi
public data class LayerAsk(
  val hdrTransfer: HdrTransfer?,
  val transitions: Boolean,
  val looping: Boolean,
) {
  /**
   * Whether the plan keeps an HDR grade.
   *
   * This holds for an HLG and a PQ grade alike.
   */
  val hdr: Boolean get() = hdrTransfer != null
}

/**
 * Why a backend that draws layers cannot draw the one [ask] describes, or null when it can.
 *
 * A layer on a kept HDR grade, with a transition on one of its clips, or that loops is not drawn by any backend yet,
 * so each is refused with what to change.
 */
@InternalFilmstripApi
public fun layerLimit(ask: LayerAsk): String? =
  when {
    ask.hdr -> LAYER_HDR_PENDING
    ask.transitions -> LAYER_TRANSITIONS_PENDING
    ask.looping -> LAYER_LOOPING_PENDING
    else -> null
  }

/**
 * Why a backend cannot draw a layer it has not opted into.
 */
@InternalFilmstripApi
public const val LAYER_UNSUPPORTED: String =
  "This backend cannot draw a track over the primary one yet. Set the track's content to Audio, or export with a " +
    "backend that draws layers."

/**
 * Why a layer on a kept HDR grade is refused.
 */
@InternalFilmstripApi
public const val LAYER_HDR_PENDING: String =
  "A layer on a kept HDR grade is not drawn yet. Export with HdrMode.ToneMapToSdr, or remove the layer."

/**
 * Why a layer with a transition on one of its clips is refused.
 */
@InternalFilmstripApi
public const val LAYER_TRANSITIONS_PENDING: String =
  "A transition on a layer's clip is not drawn yet. Remove the transition from the layer, or cut between its clips."

/**
 * Why a looping layer is refused.
 */
@InternalFilmstripApi
public const val LAYER_LOOPING_PENDING: String =
  "A looping layer is not drawn yet. Turn looping off on the layer, or lay its clips out as many times as it needs."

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
    val transitions = track.clips.any { it.transitionIn != null || it.transitionOut != null }
    val ask = LayerAsk(hdrTransfer = hdrTransfer, transitions = transitions, looping = track.looping)
    placed.getOrPut(ask) { PlacedLayerAsk(ask, index) }
  }
  return placed.values.toList()
}
