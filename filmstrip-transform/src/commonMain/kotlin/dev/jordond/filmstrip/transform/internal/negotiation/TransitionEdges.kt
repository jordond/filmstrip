package dev.jordond.filmstrip.transform.internal.negotiation

import dev.jordond.filmstrip.ExperimentalFilmstripApi
import dev.jordond.filmstrip.color.ArgbColor
import dev.jordond.filmstrip.edit.AudioCrossfade
import dev.jordond.filmstrip.edit.TimeRange
import dev.jordond.filmstrip.edit.Track
import dev.jordond.filmstrip.edit.Transition
import dev.jordond.filmstrip.edit.TransitionKind
import dev.jordond.filmstrip.edit.outputSlotsOf
import dev.jordond.filmstrip.edit.transitionLeadOf
import dev.jordond.filmstrip.geometry.Fill
import dev.jordond.filmstrip.media.FrameRate
import dev.jordond.filmstrip.media.MediaSource
import dev.jordond.filmstrip.transform.internal.LaidPass
import dev.jordond.filmstrip.transform.internal.resolve.GainSegment
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedGain
import dev.jordond.filmstrip.transform.internal.resolve.ResolvedTransition
import dev.jordond.filmstrip.transform.internal.resolve.TransitionPartner
import dev.jordond.filmstrip.transform.internal.resolve.crossfadeGainOf
import kotlin.time.Duration

internal class PassEdges(
  val into: ResolvedTransition?,
  val out: ResolvedTransition?,
  val ramps: List<GainRamp>,
)

internal class GainRamp(
  val from: Duration,
  val gain: ResolvedGain,
)

internal class PassShrink(
  val atStart: Duration,
  val atEnd: Duration,
)

internal fun gapColourOf(fill: Fill): ArgbColor =
  when (fill) {
    is Fill.Solid -> ArgbColor(fill.color.argb or OPAQUE_ALPHA)
    is Fill.Blurred -> ArgbColor.Black
  }

private const val OPAQUE_ALPHA = 0xFF000000.toInt()

private enum class Folded { Nothing, Outgoing, Incoming }

private class Join(
  val transition: Transition,
  val folded: Folded,
)

@OptIn(ExperimentalFilmstripApi::class)
internal class TransitionEdger(
  private val track: Track,
  private val lengths: List<Duration>,
  private val passes: List<LaidPass>,
  private val frameRate: FrameRate,
  private val gap: ArgbColor,
  private val plain: List<Boolean>,
  private val layer: Boolean = false,
) {
  private val joins: List<Join?> = passes.indices.map(::joinAfter)

  private val shrinks: List<PassShrink> =
    passes.indices.map { position ->
      PassShrink(
        atStart = joins.getOrNull(position - 1)?.takeIf { it.folded == Folded.Incoming }.windowLength(),
        atEnd = joins[position]?.takeIf { it.folded == Folded.Outgoing }.windowLength(),
      )
    }

  private val laid: List<Int> =
    passes.indices.runningFold(0) { count, position -> if (isLaid(position)) count + 1 else count }

  fun shrinkOf(position: Int): PassShrink = shrinks[position]

  fun coveredOf(position: Int): Duration =
    minOf(passes[position].length, lengths[passes[position].index] - shrinks[position].atEnd)

  fun laidLengthOf(position: Int): Duration = coveredOf(position) - shrinks[position].atStart

  fun isLaid(position: Int): Boolean = laidLengthOf(position) > Duration.ZERO

  fun edgesOf(position: Int): PassEdges {
    val pass = passes[position]
    val length = lengths[pass.index]
    val open = track.start + pass.offset
    val end = open + length
    val into = joins.getOrNull(position - 1)
    val out = joins[position]
    val last = pass.index == track.clips.lastIndex && !track.looping
    val incoming =
      when {
        into != null -> into.transition
        position == 0 -> track.clips[pass.index].transitionIn
        else -> null
      }
    val outgoing = if (out != null) out.transition else track.clips[pass.index].transitionOut.takeIf { last }
    val inLead = transitionLeadOf(incoming)
    val outTail = transitionLeadOf(outgoing)
    val intoEdge =
      incoming?.takeIf { into?.folded != Folded.Incoming }?.let {
        val partner =
          when {
            into == null -> edgeOf(it, gap)
            into.folded == Folded.Outgoing -> colourOf(it, plainColour(position - 1))
            else -> clipPartnerOf(it, position - 1)
          }
        resolved(it, TimeRange.of(open, open + inLead), partner)
      }
    val outEdge =
      outgoing?.takeIf { out?.folded != Folded.Outgoing }?.let {
        val partner =
          when {
            out == null -> edgeOf(it, gap)
            out.folded == Folded.Incoming -> colourOf(it, plainColour(position + 1))
            else -> clipPartnerOf(it, position + 1)
          }
        resolved(it, TimeRange.of(end - outTail, end), partner)
      }
    val outFrom = length - shrinks[position].atStart - outTail
    return PassEdges(
      into = intoEdge,
      out = outEdge,
      ramps =
        listOfNotNull(
          incoming?.takeIf { intoEdge != null }?.let { rampOf(it, Duration.ZERO, inLead, rising = true) },
          outgoing?.takeIf { outEdge != null }?.let { rampOf(it, outFrom, outTail, rising = false) },
        ),
    )
  }

  private fun joinAfter(position: Int): Join? {
    val next = passes.getOrNull(position + 1) ?: return null
    val transition = track.clips[next.index].transitionIn ?: return null
    val folded =
      when {
        transition.kind is TransitionKind.FadeThrough -> Folded.Nothing
        plain[passes[position].index] -> Folded.Outgoing
        plain[next.index] -> Folded.Incoming
        else -> Folded.Nothing
      }
    return Join(transition, folded)
  }

  private fun Join?.windowLength(): Duration = this?.let { transitionLeadOf(it.transition) } ?: Duration.ZERO

  private fun plainColour(position: Int): ArgbColor =
    (track.clips[passes[position].index].source as MediaSource.Solid).color

  private fun edgeOf(
    transition: Transition,
    gapColour: ArgbColor,
  ): TransitionPartner =
    if (layer && transition.kind !is TransitionKind.FadeThrough) {
      TransitionPartner.Beneath
    } else {
      colourOf(transition, gapColour)
    }

  private fun colourOf(
    transition: Transition,
    gapColour: ArgbColor,
  ): TransitionPartner.Colour =
    when (val kind = transition.kind) {
      is TransitionKind.FadeThrough -> TransitionPartner.Colour(kind.color)
      else -> TransitionPartner.Colour(gapColour)
    }

  private fun clipPartnerOf(
    transition: Transition,
    other: Int,
  ): TransitionPartner =
    when (val kind = transition.kind) {
      is TransitionKind.FadeThrough -> TransitionPartner.Colour(kind.color)
      else -> TransitionPartner.Clip(laid[other])
    }

  private fun resolved(
    transition: Transition,
    window: TimeRange,
    partner: TransitionPartner,
  ): ResolvedTransition =
    ResolvedTransition(
      kind = if (transition.kind is TransitionKind.FadeThrough) TransitionKind.Dissolve else transition.kind,
      window = window,
      slots = outputSlotsOf(window, frameRate),
      easing = transition.easing,
      partner = partner,
    )

  private fun rampOf(
    transition: Transition,
    from: Duration,
    length: Duration,
    rising: Boolean,
  ): GainRamp? =
    if (transition.kind is TransitionKind.FadeThrough && transition.audio == AudioCrossfade.Cut) {
      null
    } else {
      GainRamp(from, crossfadeGainOf(transition.audio, length, rising))
    }
}

internal fun ResolvedGain.rampedBy(
  ramps: List<GainRamp>,
  length: Duration,
): ResolvedGain {
  if (ramps.isEmpty()) return this
  val pieces = mutableListOf<GainSegment>()
  var cursor = Duration.ZERO
  ramps.sortedBy { it.from }.forEach { ramp ->
    ramp.gain.segments.forEach { segment ->
      val start = ramp.from + segment.start
      val end = minOf(ramp.from + segment.end, length)
      if (end > start) {
        if (start > cursor) pieces += GainSegment(cursor, start, 1f, 1f)
        pieces += GainSegment(start, end, segment.gainAt(start - ramp.from), segment.gainAt(end - ramp.from))
        cursor = end
      }
    }
  }
  if (length > cursor) pieces += GainSegment(cursor, length, 1f, 1f)
  return this * ResolvedGain(pieces)
}
