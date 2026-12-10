package dev.jordond.filmstrip.transform.internal.negotiation

import dev.jordond.filmstrip.ExperimentalFilmstripApi
import dev.jordond.filmstrip.InternalFilmstripApi
import dev.jordond.filmstrip.edit.Composition
import dev.jordond.filmstrip.edit.TrackContent
import dev.jordond.filmstrip.edit.TransitionKind
import dev.jordond.filmstrip.media.HdrTransfer
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedClip
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedTrack
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedTransition
import dev.jordond.filmstrip.transform.internal.resolve.TransitionPartner

/**
 * What a transition asks of a backend, the question an export driver answers with a reason or null.
 *
 * @property kind The kind of the transition.
 * @property shape What sits on the other side of the transition.
 * @property drawsPicture Whether the plan draws the picture the transition mixes.
 * @property overlapsSound Whether both sides of the transition sound at once.
 * @property hdrTransfer The transfer of the HDR grade the plan keeps, or null when it keeps none.
 */
@InternalFilmstripApi
public data class TransitionAsk(
  val kind: TransitionKind,
  val shape: TransitionShape,
  val drawsPicture: Boolean,
  val overlapsSound: Boolean,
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
 * What sits on the other side of a transition.
 */
@InternalFilmstripApi
public enum class TransitionShape {
  /**
   * A colour, the gap colour at a track's edge or the colour of a fade through.
   */
  @InternalFilmstripApi
  WithColour,

  /**
   * A clip that is a still, a solid, or a video that is not decoded.
   */
  @InternalFilmstripApi
  WithStill,

  /**
   * A clip that decodes video, on both sides.
   */
  @InternalFilmstripApi
  BetweenVideos,

  /**
   * Whatever is drawn beneath a layer, which the layer's edge mixes with.
   */
  @InternalFilmstripApi
  OverBeneath,
}

/**
 * Why a backend cannot draw a transition it has not opted into.
 */
@InternalFilmstripApi
public const val TRANSITION_UNSUPPORTED: String =
  "This backend cannot draw a transition between clips yet. Remove the transition, or export with a backend that " +
    "supports it."

internal class PlacedTransitionAsk(
  val ask: TransitionAsk,
  val trackIndex: Int,
  val clipIndex: Int,
)

/**
 * Every distinct question the transitions laid on [tracks] put to a backend, each with the first edge that asks it.
 *
 * The shape of an ask is what the plan lays, so a solid folded into a colour asks about a colour and one that did not
 * fold asks about a still. [edit] is the composition [tracks] were laid from, which says whether a clip is heard.
 */
@OptIn(ExperimentalFilmstripApi::class)
internal fun transitionAsksOf(
  tracks: List<ResolvedTrack>,
  edit: Composition,
  streams: Streams,
  ask: Ask,
  hdrTransfer: HdrTransfer?,
): List<PlacedTransitionAsk> {
  val placed = linkedMapOf<TransitionAsk, PlacedTransitionAsk>()
  tracks.forEachIndexed { trackIndex, laid ->
    val track = edit.tracks[trackIndex]
    val draws = streams.keepVideo && laid.content != TrackContent.Audio

    fun add(
      edge: ResolvedTransition,
      sounds: Boolean,
      shape: TransitionShape,
      clip: ResolvedClip,
    ) {
      val key = TransitionAsk(edge.kind, shape, draws, sounds, hdrTransfer)
      placed.getOrPut(key) { PlacedTransitionAsk(key, trackIndex, clip.sourceIndex) }
    }

    fun heard(clip: ResolvedClip): Boolean = !clipIsSilent(edit, streams, track, track.clips[clip.sourceIndex], ask)

    fun place(
      clip: ResolvedClip,
      edge: ResolvedTransition,
    ) {
      when (val partner = edge.partner) {
        is TransitionPartner.Colour -> {
          add(edge, false, TransitionShape.WithColour, clip)
        }
        TransitionPartner.Beneath -> {
          add(edge, false, TransitionShape.OverBeneath, clip)
        }
        is TransitionPartner.Clip -> {
          val other = laid.clips[partner.index]
          val videos = draws && clip.decodesVideo() && other.decodesVideo()
          val shape = if (videos) TransitionShape.BetweenVideos else TransitionShape.WithStill
          add(edge, heard(clip) && heard(other), shape, clip)
        }
      }
    }
    laid.clips.forEach { clip -> clip.transitionIn?.let { place(clip, it) } }
    laid.clips.forEach { clip ->
      clip.transitionOut?.takeIf { it.partner !is TransitionPartner.Clip }?.let { place(clip, it) }
    }
  }
  return placed.values.toList()
}

private fun ResolvedClip.decodesVideo(): Boolean =
  source !is MediaSource.Solid && source !is MediaSource.Image && info.video != null
